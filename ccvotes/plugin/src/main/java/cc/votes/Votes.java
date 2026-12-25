package cc.votes;

import cc.crates.api.GrantResult;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * The vote ledger: every delivered vote becomes exactly one row, is judged once, and pays at most one Vote Crate Key. The only limit is how often
 * a site lets the same name vote ({@link Site#hours}). CCCrates owns the keys; this class only asks it. No Bukkit in here.
 * <p>The name in a vote is typed by a stranger on a website, so it is never trusted as an account: a key is only requested for an account that
 * has logged in on this server with that name. Until then the vote waits.
 */
public final class Votes {
    public enum State {
        /** Accepted, key not given yet: the account has not logged in, or CCCrates is not available. */
        PENDING,
        GRANTED,
        /** Accepted and counted on a site whose rules do not allow rewards. */
        COUNTED,
        /** Same vote again, or too soon after the last one on the same site. */
        DUPLICATE,
        /** The service name is not in config.yml. Judged again by {@link #retry()} after the Owner adds it. */
        UNKNOWN,
        /** Not a possible player name. */
        INVALID,
        /** CCCrates refused for a reason that waiting does not fix. The Owner can retry. */
        FAILED,
        /** Nobody with that name logged in in time. */
        EXPIRED
    }

    public record Entry(long id, String site, String service, String name, String stamp, long received, State state, String detail, UUID account, long settled, long voted) { }
    public record Account(UUID id, String name) { }
    public record Settings(List<Site> sites, int expireDays, int maxPerHour) {
        public Site byService(String service) { return sites.stream().filter(s -> s.sends(service)).findFirst().orElse(null); }
        public Site byId(String id) { return sites.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null); }
    }
    /** Asks CCCrates for one key. The source id is stable, so asking twice can never pay twice. */
    public interface Keys { CompletableFuture<GrantResult> grant(UUID account, String source); }
    /** Called after a vote reached its final state (any thread). */
    public interface Settled { void settled(Entry e); }

    static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");
    /** Votes that count, whatever became of the reward. */
    static final String VALID = "state IN ('PENDING','GRANTED','COUNTED','FAILED','EXPIRED')";
    private static final String COLUMNS = "id, site, service, name, stamp, received, state, detail, account, settled, voted";
    private static final Pattern NAME = Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");      // Bedrock players have a dot in front
    private static final long MINUTE = 60_000L, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
    /** A site's 24 hours can look a little shorter here because two deliveries never take equally long. */
    static final long SLACK = 5 * MINUTE;

    private final Db db;
    private final Supplier<Settings> settings;
    private final Keys keys;
    private final Streaks streaks;
    private final Settled listener;
    private final LongSupplier clock;
    private final Logger log;
    private final Set<Long> asking = new HashSet<>();
    private long hour, stored;

    public Votes(Db db, Supplier<Settings> settings, Keys keys, Settled listener, LongSupplier clock, Logger log) throws SQLException {
        this.db = db; this.streaks = new Streaks(db, clock); this.settings = settings; this.keys = keys; this.listener = listener; this.clock = clock; this.log = log;
        for (Entry e : db.list("SELECT " + COLUMNS + " FROM vote WHERE day = ''", Votes::map)) {      // stored by 1.0.0
            long at = voted(e.stamp(), e.received());
            db.run("UPDATE vote SET voted = ?, day = ? WHERE id = ?", at, Streaks.day(at), e.id());
        }
    }

    public Streaks streaks() { return streaks; }

    /** When the player voted, as the site says it, so that a late delivery still counts for the right day. A missing or impossible time means now. */
    static long voted(String stamp, long received) {
        if (!stamp.matches("\\d{10}|\\d{13}")) return received;
        long t = Long.parseLong(stamp) * (stamp.length() == 10 ? 1000 : 1);
        return t > received || t < received - 7 * DAY ? received : t;
    }

    // ------------------------------------------------------------------ receiving

    /** Judges and stores one delivered vote, then tries to pay it. Null when it was dropped by the flood guard. */
    public synchronized Entry receive(String service, String name, String stamp) throws SQLException {
        Settings s = settings.get();
        long now = clock.getAsLong();
        if (now / HOUR != hour) { hour = now / HOUR; stored = 0; }
        if (++stored > s.maxPerHour()) {
            if (stored == s.maxPerHour() + 1L) log.warning("More than " + s.maxPerHour() + " votes in one hour: the rest of this hour is ignored. Somebody may be abusing a vote token.");
            return null;
        }
        service = cut(service, 64); name = cut(name, 32); stamp = cut(stamp, 64);
        Site site = s.byService(service);
        name = owner(name);
        long at = voted(stamp, now);
        State state; String detail;
        if (!NAME.matcher(name).matches()) { state = State.INVALID; detail = "not a possible player name"; }
        else if (site == null) { state = State.UNKNOWN; detail = "service name is not in config.yml"; }
        else {
            String again = duplicate(site, name, stamp, at, Long.MAX_VALUE);
            state = again != null ? State.DUPLICATE : site.reward() ? State.PENDING : State.COUNTED;
            detail = again != null ? again : "";
        }
        long id = db.insert("INSERT INTO vote(site, service, name, name_lower, stamp, received, state, detail, voted, day) VALUES(?,?,?,?,?,?,?,?,?,?)",
            site == null ? "" : site.id(), service, name, lower(name), stamp, now, state, detail, at, Streaks.day(at));
        if (state == State.PENDING || state == State.COUNTED) attach(entry(id));
        if (state == State.PENDING) settle(id);
        return entry(id);
    }

    /** Why this is not a new vote, or null. {@code at} is when the player voted. Only votes stored before {@code before} are compared. */
    private String duplicate(Site site, String name, String stamp, long at, long before) throws SQLException {
        if (!stamp.isBlank() && db.count("SELECT COUNT(*) FROM vote WHERE site = ? AND name_lower = ? AND stamp = ? AND id < ? AND " + VALID, site.id(), lower(name), stamp, before) > 0)
            return "this exact vote was delivered before";
        long wait = site.hours() * HOUR - SLACK;
        Long near = db.one("SELECT voted FROM vote WHERE site = ? AND name_lower = ? AND id < ? AND voted > ? AND voted < ? AND " + VALID + " LIMIT 1", r -> r.getLong(1), site.id(), lower(name), before, at - wait, at + wait);
        return near != null ? "already voted here " + Math.abs(at - near) / MINUTE + " min apart" : null;
    }

    // ------------------------------------------------------------------ paying

    /** Some sites do not take the dot of a Bedrock name. A name no account here has goes to the Bedrock player it belongs to, if there is one. */
    private String owner(String name) throws SQLException {
        if (name.startsWith(".") || !NAME.matcher(name).matches() || account(name) != null) return name;
        Account bedrock = account("." + name);
        return bedrock == null ? name : bedrock.name();
    }

    /** The account that owns a name: the exact spelling first, otherwise whoever logged in last with it. Null when nobody did. */
    public Account account(String name) throws SQLException {
        return db.one("SELECT uuid, name FROM account WHERE name_lower = ? ORDER BY name = ? DESC, seen DESC LIMIT 1", r -> new Account(UUID.fromString(r.getString(1)), r.getString(2)), lower(name), name);
    }

    /** A player proved with the login plugin that this account is theirs. Pays what was waiting for the name. */
    public void loggedIn(UUID id, String name) throws SQLException {
        db.run("INSERT INTO account(uuid, name, name_lower, seen) VALUES(?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, name_lower = excluded.name_lower, seen = excluded.seen",
            id, name, lower(name), clock.getAsLong());
        for (Entry e : db.list("SELECT " + COLUMNS + " FROM vote WHERE account IS NULL AND name_lower = ? AND state IN ('PENDING','COUNTED','FAILED')", Votes::map, lower(name))) attach(e);
        streaks.earn(id);
        for (long v : db.list("SELECT id FROM vote WHERE state = 'PENDING' AND name_lower = ? AND retry_at <= ? ORDER BY id", r -> r.getLong(1), lower(name), clock.getAsLong())) settle(v);
    }

    /** Fixes which account a vote belongs to, before anything is paid, so that it can never move to a lookalike name. Null when nobody logged in with it yet. */
    private UUID attach(Entry e) throws SQLException {
        if (e.account() != null) return e.account();
        Account a = account(e.name());
        if (a == null) return null;
        db.run("UPDATE vote SET account = ? WHERE id = ? AND account IS NULL", a.id(), e.id());
        streaks.earn(a.id());
        return a.id();
    }

    /** Pays waiting votes of known accounts that are due again, and expires old ones. Called once a minute. */
    public void sweep() throws SQLException {
        long now = clock.getAsLong();
        for (long v : db.list("SELECT id FROM vote WHERE state = 'PENDING' AND retry_at <= ? AND name_lower IN (SELECT name_lower FROM account) ORDER BY id LIMIT 50", r -> r.getLong(1), now)) settle(v);
        db.run("UPDATE vote SET state = 'EXPIRED', settled = ?, detail = 'nobody with this name logged in' WHERE state = 'PENDING' AND received < ? AND name_lower NOT IN (SELECT name_lower FROM account)",
            now, now - settings.get().expireDays() * DAY);
        db.run("DELETE FROM vote WHERE state IN ('DUPLICATE','UNKNOWN','INVALID') AND received < ?", now - 30 * DAY);
    }

    /** Owner button: failed votes get another chance, and unknown services are judged again with today's config. Returns how many now wait or were paid. */
    public synchronized int retry() throws SQLException {
        int n = db.run("UPDATE vote SET state = 'PENDING', settled = NULL, detail = '' WHERE state = 'FAILED'");
        for (Entry e : db.list("SELECT " + COLUMNS + " FROM vote WHERE state = 'UNKNOWN' ORDER BY id", Votes::map)) {
            Site site = settings.get().byService(e.service());
            if (site == null) continue;
            String again = duplicate(site, e.name(), e.stamp(), e.voted(), e.id());
            State st = again != null ? State.DUPLICATE : site.reward() ? State.PENDING : State.COUNTED;
            db.run("UPDATE vote SET site = ?, state = ?, detail = ? WHERE id = ?", site.id(), st, again == null ? "" : again, e.id());
            if (again == null) attach(entry(e.id()));
            if (st == State.PENDING) n++;
        }
        db.run("UPDATE vote SET retry_at = 0 WHERE state = 'PENDING'");
        sweep();
        return n;
    }

    private void settle(long id) throws SQLException {
        Entry e = entry(id);
        if (e == null || e.state() != State.PENDING) return;
        UUID a = attach(e);
        if (a == null) return;
        synchronized (asking) { if (!asking.add(id)) return; }
        CompletableFuture<GrantResult> f;
        // The time is part of the id so that a new, empty votes.db never reuses an id CCCrates already paid.
        try { f = keys.grant(a, "vote:" + e.received() + "-" + id); } catch (RuntimeException | LinkageError x) { f = CompletableFuture.failedFuture(x); }
        f.whenComplete((r, t) -> {
            try { store(id, a, t != null || r == null ? GrantResult.unavailable(String.valueOf(t)) : r); }
            catch (SQLException x) { log.log(Level.WARNING, "Vote " + id + " stays pending, its result could not be saved. CCCrates will not pay it twice.", x); }
            finally { synchronized (asking) { asking.remove(id); } }
        });
    }

    private void store(long id, UUID a, GrantResult r) throws SQLException {
        long now = clock.getAsLong();
        State to = switch (r.status()) {
            case GRANTED, ALREADY_GRANTED -> State.GRANTED;
            case CAP_REACHED, UNAVAILABLE -> State.PENDING;       // a legitimate vote is never dropped
            case DENIED -> State.FAILED;
        };
        if (to == State.PENDING) {
            long next = r.status() == GrantResult.Status.CAP_REACHED ? weekStart(now, 1) : now + MINUTE;
            db.run("UPDATE vote SET account = ?, retry_at = ?, detail = ? WHERE id = ? AND state = 'PENDING'", a, next, r.detail(), id);
        } else if (db.run("UPDATE vote SET state = ?, account = ?, settled = ?, detail = ? WHERE id = ? AND state = 'PENDING'", to, a, now, r.detail(), id) == 1) {
            listener.settled(entry(id));
        }
    }

    /** Paid votes the player has not been told about, marked as told. */
    public synchronized List<Entry> news(UUID account) throws SQLException {
        List<Entry> l = db.list("SELECT " + COLUMNS + " FROM vote WHERE account = ? AND told = 0 AND state = 'GRANTED' ORDER BY id", Votes::map, account);
        if (!l.isEmpty()) db.run("UPDATE vote SET told = 1 WHERE account = ? AND told = 0 AND state = 'GRANTED'", account);
        return l;
    }

    // ------------------------------------------------------------------ reading

    public Entry entry(long id) throws SQLException { return db.one("SELECT " + COLUMNS + " FROM vote WHERE id = ?", Votes::map, id); }

    /** Newest first. {@code where} is one of this plugin's own fixed conditions, never user text. */
    public List<Entry> page(String where, int limit, int offset, Object... a) throws SQLException {
        Object[] all = java.util.Arrays.copyOf(a, a.length + 2); all[a.length] = limit; all[a.length + 1] = offset;
        return db.list("SELECT " + COLUMNS + " FROM vote WHERE " + where + " ORDER BY id DESC LIMIT ? OFFSET ?", Votes::map, all);
    }

    public long count(String where, Object... a) throws SQLException { return db.count("SELECT COUNT(*) FROM vote WHERE " + where, a); }
    public long voters(long since) throws SQLException { return db.count("SELECT COUNT(DISTINCT name_lower) FROM vote WHERE received >= ? AND " + VALID, since); }
    public List<String> top(long since, int n) throws SQLException {
        return db.list("SELECT MAX(name), COUNT(*) FROM vote WHERE received >= ? AND " + VALID + " GROUP BY name_lower ORDER BY 2 DESC, 1 LIMIT ?", r -> r.getString(1) + ": " + r.getLong(2), since, n);
    }

    /** When this name last had a valid vote on the site, 0 for never. */
    public long last(Site site, String name) throws SQLException { return db.count("SELECT COALESCE(MAX(voted), 0) FROM vote WHERE site = ? AND name_lower = ? AND " + VALID, site.id(), lower(name)); }

    public long last(Site site) throws SQLException { return db.count("SELECT COALESCE(MAX(received), 0) FROM vote WHERE site = ? AND " + VALID, site.id()); }

    /** Monday 00:00 Pacific, like CCCrates' weekly limits, {@code plus} weeks from now. */
    public static long weekStart(long now, int plus) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(now), ZONE).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(plus).atStartOfDay(ZONE).toInstant().toEpochMilli();
    }
    public static long dayStart(long now) { return LocalDate.ofInstant(Instant.ofEpochMilli(now), ZONE).atStartOfDay(ZONE).toInstant().toEpochMilli(); }
    public static long monthStart(long now) { return LocalDate.ofInstant(Instant.ofEpochMilli(now), ZONE).withDayOfMonth(1).atStartOfDay(ZONE).toInstant().toEpochMilli(); }

    private static Entry map(ResultSet r) throws SQLException {
        String acc = r.getString(9);
        return new Entry(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getLong(6), State.valueOf(r.getString(7)), r.getString(8), acc == null ? null : UUID.fromString(acc), r.getLong(10), r.getLong(11));
    }
    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
    private static String cut(String s, int n) { s = s == null ? "" : s.trim(); return s.length() > n ? s.substring(0, n) : s; }
}
