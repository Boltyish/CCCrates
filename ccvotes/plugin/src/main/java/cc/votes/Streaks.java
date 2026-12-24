package cc.votes;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Voting streaks. A day counts when the account has at least one valid vote on it, on any site. Days are Pacific days of the original vote.
 * The streak is always worked out from the stored votes, so a late or repeated delivery cannot bend it. Every seven days in a row earn one
 * reward, which is stored for good: a missed day ends the streak, never the reward.
 * <p>A reward has two parts, and each part can be claimed once: the (reward, part) row is the receipt. No Bukkit in here.
 */
public final class Streaks {
    /** The two parts of a reward. */
    public enum Part { TRIM, MATERIAL }
    public record Streak(int days, boolean today) {
        /** Days done in the current round of seven. After a full round the next vote starts a new one. */
        public int progress() { int d = days % WEEK; return d == 0 && days > 0 && today ? WEEK : d; }
    }
    /** An item that was being handed out. {@code before} is how many of it the player had, already saved to disk. */
    public record Open(long reward, Part part, String item, String place, int before, UUID account) { }

    static final int WEEK = 7;
    private final Db db;
    private final LongSupplier clock;

    public Streaks(Db db, LongSupplier clock) { this.db = db; this.clock = clock; }

    public static LocalDate day(long at) { return LocalDate.ofInstant(Instant.ofEpochMilli(at), Votes.ZONE); }

    private TreeSet<LocalDate> days(UUID account) throws SQLException {
        return new TreeSet<>(db.list("SELECT DISTINCT day FROM vote WHERE account = ? AND " + Votes.VALID, r -> LocalDate.parse(r.getString(1)), account));
    }

    /** Yesterday's streak is still alive until today ends. */
    public Streak streak(UUID account) throws SQLException {
        TreeSet<LocalDate> d = days(account);
        LocalDate today = day(clock.getAsLong());
        boolean voted = d.contains(today);
        int n = 0;
        for (LocalDate x = voted ? today : today.minusDays(1); d.contains(x); x = x.minusDays(1)) n++;
        return new Streak(n, voted);
    }

    /** Stores every reward the account's votes have earned and that is not stored yet. Safe to call any number of times. Returns how many are new. */
    public synchronized int earn(UUID account) throws SQLException {
        int added = 0;
        TreeSet<LocalDate> d = days(account);
        while (!d.isEmpty()) {
            LocalDate from = d.first(), to = from;
            while (d.remove(to)) to = to.plusDays(1);
            LocalDate end = to.minusDays(1);
            int due = (int) (to.toEpochDay() - from.toEpochDay()) / WEEK;
            // A late vote can join two streaks. Rewards already earned inside the joined one count, so nothing is earned twice.
            long have = db.count("SELECT COUNT(*) FROM reward WHERE account = ? AND day BETWEEN ? AND ?", account, from.toString(), end.toString());
            for (int k = 1; k <= due && have < due; k++) {
                if (db.run("INSERT OR IGNORE INTO reward(account, day, earned) VALUES(?,?,?)", account, from.plusDays((long) k * WEEK - 1).toString(), clock.getAsLong()) == 1) { have++; added++; }
            }
        }
        return added;
    }

    /** Rewards whose part nobody claimed yet. */
    public long waiting(UUID account, Part part) throws SQLException {
        return db.count("SELECT COUNT(*) FROM reward r WHERE account = ? AND NOT EXISTS (SELECT 1 FROM claim c WHERE c.reward = r.id AND c.part = ?)", account, part);
    }

    /** Reserves the oldest unclaimed part. Null when there is none. From now on nobody can claim it again unless {@link #release} is called. */
    public synchronized Open begin(UUID account, Part part, String item, String place, int before) throws SQLException {
        Long id = db.one("SELECT id FROM reward r WHERE account = ? AND NOT EXISTS (SELECT 1 FROM claim c WHERE c.reward = r.id AND c.part = ?) ORDER BY day LIMIT 1", r -> r.getLong(1), account, part);
        if (id == null) return null;
        db.run("INSERT INTO claim(reward, part, item, place, before, state, at) VALUES(?,?,?,?,?,'OPEN',?)", id, part, item, place, before, clock.getAsLong());
        return new Open(id, part, item, place, before, account);
    }
    public void finish(Open o) throws SQLException { db.run("UPDATE claim SET state = 'DONE', at = ? WHERE reward = ? AND part = ? AND state = 'OPEN'", clock.getAsLong(), o.reward(), o.part()); }
    /** Only when the item certainly did not reach the player. */
    public void release(Open o) throws SQLException { db.run("DELETE FROM claim WHERE reward = ? AND part = ? AND state = 'OPEN'", o.reward(), o.part()); }

    /** Claims a crash or a disk error left open. */
    public List<Open> unfinished() throws SQLException {
        return db.list("SELECT c.reward, c.part, c.item, c.place, c.before, r.account FROM claim c JOIN reward r ON r.id = c.reward WHERE c.state = 'OPEN' ORDER BY c.at",
            r -> new Open(r.getLong(1), Part.valueOf(r.getString(2)), r.getString(3), r.getString(4), r.getInt(5), UUID.fromString(r.getString(6))));
    }

    public long earned() throws SQLException { return db.count("SELECT COUNT(*) FROM reward"); }
    public long claimed(Part p) throws SQLException { return db.count("SELECT COUNT(*) FROM claim WHERE part = ? AND state = 'DONE'", p); }
}
