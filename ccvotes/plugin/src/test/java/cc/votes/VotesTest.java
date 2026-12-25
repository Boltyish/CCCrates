package cc.votes;

import cc.crates.api.GrantResult;
import cc.votes.Votes.Entry;
import cc.votes.Votes.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** The vote ledger against a real SQLite file and a stand-in for CCCrates that behaves like its producer API: idempotent, and with shared caps if the Owner turns them on. */
class VotesTest {
    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;
    private static final UUID ALEX = UUID.nameUUIDFromBytes("OfflinePlayer:Alex".getBytes()), LOWER = UUID.nameUUIDFromBytes("OfflinePlayer:alex".getBytes());

    @TempDir Path dir;
    private Db db;
    private Votes votes;
    private long now = Instant.parse("2026-12-23T18:00:00Z").toEpochMilli();      // Wednesday, 10:00 Pacific
    private Votes.Settings settings = settings(true, 500);
    private final List<Entry> settled = new ArrayList<>();

    // stand-in CCCrates
    private boolean up = true, denied;
    private final Set<String> paid = new HashSet<>();
    private final List<UUID> keys = new ArrayList<>();
    private final java.util.Map<String, Integer> weeks = new java.util.HashMap<>();
    private int ceiling = Integer.MAX_VALUE;

    private static Votes.Settings settings(boolean reward, int perHour) {
        return new Votes.Settings(List.of(new Site("eag", "Eaglercraft", "https://e", List.of("Eaglercraft"), 24, reward, "PAPER", ""), new Site("mcsl", "MCSL", "https://m", List.of("MCSL"), 24, true, "PAPER", "")), 60, perHour);
    }

    private CompletableFuture<GrantResult> grant(UUID id, String source) {
        if (!up) return CompletableFuture.completedFuture(GrantResult.unavailable("down"));
        if (denied) return CompletableFuture.completedFuture(GrantResult.denied("no"));
        if (paid.contains(source)) return CompletableFuture.completedFuture(GrantResult.already("again"));
        if (weeks.merge(id + ":" + Votes.weekStart(now, 0), 1, Integer::sum) > ceiling) return CompletableFuture.completedFuture(GrantResult.capped("Cap reached: Vote 1/week"));
        paid.add(source); keys.add(id);
        return CompletableFuture.completedFuture(GrantResult.granted(1, "Granted"));
    }

    @BeforeEach void open() throws Exception { db = new Db(new File(dir.toFile(), "votes.db")); votes = make(this::grant); }
    @AfterEach void close() throws Exception { db.close(); }
    private Votes make(Votes.Keys k) throws Exception { return new Votes(db, () -> settings, k, settled::add, () -> now, Logger.getLogger("test")); }

    private Entry vote(String service, String name, String stamp) throws Exception { return votes.receive(service, name, stamp); }
    private State state(Entry e) throws Exception { return votes.entry(e.id()).state(); }

    @Test void aKnownAccountIsPaidAtOnceEvenOffline() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "1").state());
        assertEquals(List.of(ALEX), keys);
        assertEquals(1, votes.news(ALEX).size(), "told at the next login");
        assertEquals(0, votes.news(ALEX).size(), "and only once");
    }

    @Test void aNameNobodyLoggedInWithWaitsForTheLogin() throws Exception {
        Entry e = vote("Eaglercraft", "Alex", "1");
        assertEquals(State.PENDING, e.state());
        votes.sweep();
        assertTrue(keys.isEmpty(), "never paid to an unproven account");
        votes.loggedIn(ALEX, "Alex");
        assertEquals(State.GRANTED, state(e));
        assertEquals(List.of(ALEX), keys);
    }

    @Test void theSameVoteTwiceCountsOnce() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        vote("Eaglercraft", "Alex", "77");
        assertEquals(State.DUPLICATE, vote("Eaglercraft", "Alex", "77").state());
        now += 3 * DAY;
        assertEquals(State.DUPLICATE, vote("eaglercraft", "ALEX", "77").state(), "a replay days later, in another spelling");
        assertEquals(1, keys.size());
        assertEquals(1, votes.count(Votes.VALID));
    }

    @Test void everySiteFollowsItsOwnVotingLimit() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "1").state());
        assertEquals(State.GRANTED, vote("MCSL", "Alex", "1").state(), "each listing has its own 24 hours");
        now += 23 * HOUR + 50 * 60_000;
        assertEquals(State.DUPLICATE, vote("Eaglercraft", "Alex", "2").state(), "ten minutes too early");
        now += 10 * 60_000 - 3_000;
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "3").state(), "24 h on the site, 3 s less here; the refused vote did not restart the wait");
        assertEquals(3, keys.size());
    }

    @Test void aWholeWeekOfVotingOnEveryListingIsPaid() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        now = Votes.weekStart(now, 1);
        for (int day = 0; day < 7; day++, now += DAY) for (String s : List.of("Eaglercraft", "MCSL")) assertEquals(State.GRANTED, vote(s, "Alex", "d" + day).state());
        assertEquals(14, keys.size());
    }

    @Test void ifTheOwnerTurnsSharedCapsOnVotesWaitInsteadOfGettingLost() throws Exception {
        ceiling = 1;
        votes.loggedIn(ALEX, "Alex");
        vote("Eaglercraft", "Alex", "1");
        Entry second = vote("MCSL", "Alex", "2");
        assertEquals(State.PENDING, second.state());
        now += HOUR; votes.sweep();
        assertEquals(State.PENDING, state(second));
        now = Votes.weekStart(now, 1) + 1; votes.sweep();
        assertEquals(State.GRANTED, state(second));
    }

    // ------------------------------------------------------------------ streaks

    private static final Streaks.Part TRIM = Streaks.Part.TRIM, MATERIAL = Streaks.Part.MATERIAL;
    private Streaks.Streak streak() throws Exception { return votes.streaks().streak(ALEX); }
    private void at(String utc) { now = Instant.parse(utc).toEpochMilli(); }
    private void voteDays(int n) throws Exception { for (int i = 0; i < n; i++, now += DAY) vote("Eaglercraft", "Alex", "day" + now); }

    @Test void twoSitesOnOneDayGiveTwoKeysAndOneStreakDay() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        vote("Eaglercraft", "Alex", "1"); vote("MCSL", "Alex", "1");
        assertEquals(2, keys.size());
        assertEquals(new Streaks.Streak(1, true), streak());
        now += DAY;
        assertEquals(new Streaks.Streak(1, false), streak(), "still alive, today's vote is missing");
        vote("MCSL", "Alex", "2");
        assertEquals(new Streaks.Streak(2, true), streak());
    }

    @Test void duplicatesNeverMoveTheStreakOrEarnAnything() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        voteDays(6);
        String stamp = "day" + (now - DAY);
        assertEquals(State.DUPLICATE, vote("Eaglercraft", "Alex", stamp).state(), "yesterday's vote delivered again on day 7");
        assertEquals(new Streaks.Streak(6, false), streak());
        assertEquals(0, votes.streaks().waiting(ALEX, TRIM));
        assertEquals(6, keys.size());
    }

    @Test void theDayChangesAtMidnightPacific() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        at("2026-12-24T07:59:00Z"); vote("Eaglercraft", "Alex", "1");
        assertEquals(new Streaks.Streak(1, true), streak());
        at("2026-12-24T08:01:00Z");
        assertEquals(new Streaks.Streak(1, false), streak());
        vote("MCSL", "Alex", "1");
        assertEquals(new Streaks.Streak(2, true), streak());
    }

    @Test void aMissedDayResetsTheStreak() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        voteDays(5);
        assertEquals(5, streak().days());
        now += DAY;
        assertEquals(new Streaks.Streak(0, false), streak());
        vote("Eaglercraft", "Alex", "new");
        assertEquals(new Streaks.Streak(1, true), streak());
    }

    @Test void offlineVotesCountForTheDayTheyWereCast() throws Exception {
        voteDays(3);                                            // nobody has ever logged in with this name
        assertTrue(keys.isEmpty());
        now -= DAY; votes.loggedIn(ALEX, "Alex");
        assertEquals(3, keys.size());
        assertEquals(new Streaks.Streak(3, true), streak());
    }

    /** The voting port was unreachable and the site delivers two days of votes at once, newest first. */
    @Test void lateDeliveriesKeepTheirOriginalDayAndAreAllPaid() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "" + (now - 1000)).state());
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "" + (now - 2 * DAY)).state());
        assertEquals(State.GRANTED, vote("Eaglercraft", "Alex", "" + (now - DAY) / 1000).state(), "in seconds");
        assertEquals(new Streaks.Streak(3, true), streak());
        assertEquals(State.DUPLICATE, vote("Eaglercraft", "Alex", "" + (now - DAY - HOUR)).state(), "one hour from another vote on that site");
        assertEquals(3, keys.size());
        for (String odd : List.of("", "0", "1790000000000", "" + (now + DAY), "2026-12-01 10:00", "99999999999999999999")) assertEquals(now, Votes.voted(odd, now), odd);
    }

    @Test void everySevenDaysEarnOneRewardThatOutlivesTheStreak() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        voteDays(6);
        assertEquals(0, votes.streaks().waiting(ALEX, TRIM));
        vote("Eaglercraft", "Alex", "7"); vote("MCSL", "Alex", "7");
        assertEquals(1, votes.streaks().waiting(ALEX, TRIM));
        assertEquals(1, votes.streaks().waiting(ALEX, MATERIAL));
        assertEquals(7, streak().progress());
        now += DAY;
        assertEquals(0, streak().progress(), "next round");
        voteDays(7);
        assertEquals(2, votes.streaks().waiting(ALEX, TRIM));
        now += 5 * DAY;
        assertEquals(0, streak().days());
        votes.loggedIn(ALEX, "Alex"); votes.streaks().earn(ALEX);
        assertEquals(2, votes.streaks().waiting(ALEX, TRIM), "kept, and not earned again");
    }

    @Test void aLateVoteThatJoinsTwoStreaksEarnsOnlyWhatIsMissing() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        voteDays(3); long gap = now; now += DAY; voteDays(3); now -= DAY;
        assertEquals(3, streak().days());
        assertEquals(0, votes.streaks().waiting(ALEX, TRIM));
        vote("Eaglercraft", "Alex", "" + gap);
        assertEquals(7, streak().days());
        assertEquals(1, votes.streaks().waiting(ALEX, TRIM));
        now += DAY; voteDays(7); long gap2 = now; now += DAY; voteDays(7); now -= DAY;      // 14 days, a gap, 7 days
        assertEquals(3, votes.streaks().waiting(ALEX, TRIM));
        vote("Eaglercraft", "Alex", "" + gap2);
        assertEquals(22, streak().days());
        assertEquals(3, votes.streaks().waiting(ALEX, TRIM), "22 days in a row are three rounds");
    }

    @Test void eachPartIsClaimedOnceAlsoAcrossARestart() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        voteDays(7);
        Streaks.Open a = votes.streaks().begin(ALEX, TRIM, "COAST", "Survival", 2);
        assertNotNull(a);
        assertNull(votes.streaks().begin(ALEX, TRIM, "WARD", "Survival", 0), "reserved");
        db.close(); open();                                     // the server died while the item was handed out
        assertEquals(List.of(a), votes.streaks().unfinished());
        assertNull(votes.streaks().begin(ALEX, TRIM, "WARD", "Survival", 0), "still reserved");
        votes.streaks().finish(a);
        db.close(); open();
        assertTrue(votes.streaks().unfinished().isEmpty());
        votes.streaks().release(a);                             // must not reopen a finished claim
        assertEquals(0, votes.streaks().waiting(ALEX, TRIM));
        assertEquals(1, votes.streaks().waiting(ALEX, MATERIAL), "the other part is separate");
        Streaks.Open b = votes.streaks().begin(ALEX, MATERIAL, "QUARTZ", "OneBlock", 0);
        votes.streaks().release(b);                             // it never arrived
        assertEquals(1, votes.streaks().waiting(ALEX, MATERIAL));
        now += 30 * DAY; votes.streaks().earn(ALEX);
        assertEquals(1, votes.streaks().waiting(ALEX, MATERIAL), "saved for later");
    }

    @Test void aLookalikeNameNeverGetsAVoteThatAlreadyBelongsToSomebody() throws Exception {
        up = false;
        votes.loggedIn(ALEX, "Alex");
        Entry e = vote("Eaglercraft", "ALEX", "1");
        now += HOUR; votes.loggedIn(LOWER, "alex");
        up = true; now += HOUR; votes.sweep();
        assertEquals(State.GRANTED, state(e));
        assertEquals(List.of(ALEX), keys);
        assertEquals(0, votes.streaks().streak(LOWER).days());
    }

    /** votes.db as 1.0.0 wrote it: no voted and day columns, no reward tables. */
    @Test void votesOf100AreKeptAndCountForStreaks() throws Exception {
        db.close();
        File old = new File(dir.toFile(), "old.db");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + old); var st = c.createStatement()) {
            st.execute("CREATE TABLE vote(id INTEGER PRIMARY KEY AUTOINCREMENT, site TEXT NOT NULL, service TEXT NOT NULL, name TEXT NOT NULL, name_lower TEXT NOT NULL, stamp TEXT NOT NULL, received INTEGER NOT NULL, "
                + "state TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '', account TEXT, settled INTEGER, retry_at INTEGER NOT NULL DEFAULT 0, told INTEGER NOT NULL DEFAULT 0)");
            st.execute("CREATE TABLE account(uuid TEXT PRIMARY KEY, name TEXT NOT NULL, name_lower TEXT NOT NULL, seen INTEGER NOT NULL)");
            st.execute("INSERT INTO account VALUES('" + ALEX + "','Alex','alex',1)");
            for (int i = 6; i >= 1; i--) st.execute("INSERT INTO vote(site,service,name,name_lower,stamp,received,state,account,told) VALUES('eag','Eaglercraft','Alex','alex','s" + i + "'," + (now - i * DAY) + ",'GRANTED','" + ALEX + "',1)");
            st.execute("INSERT INTO vote(site,service,name,name_lower,stamp,received,state) VALUES('mcsl','MCSL','Alex','alex','p'," + now + ",'PENDING')");
        }
        db = new Db(old); votes = make(this::grant);
        votes.sweep();
        assertEquals(List.of(ALEX), keys, "the waiting vote is paid, the old ones are not paid again");
        assertEquals(new Streaks.Streak(7, true), streak());
        assertEquals(1, votes.streaks().waiting(ALEX, TRIM));
    }

    @Test void onlyTheAllowedTrimsAndMaterialsAreChoices() {
        assertEquals(List.of("Bolt", "Coast", "Dune", "Flow", "Host", "Raiser", "Rib", "Sentry", "Shaper", "Snout", "Tide", "Wayfinder", "Wild"),
            Claims.choices(TRIM).stream().map(m -> Claims.name(m).replace(" Armor Trim", "")).sorted().toList(), "without Silence, Ward, Eye, Vex and Spire");
        assertEquals(10, Claims.MATERIALS.size());
        assertEquals(1, Claims.amount(TRIM));
        assertEquals(4, Claims.amount(MATERIAL));
        for (var m : java.util.stream.Stream.concat(Claims.TRIMS.stream(), Claims.MATERIALS.stream()).toList()) assertFalse(m.name().contains("NETHERITE") || m.name().contains("DEBRIS"), m.name());
        assertEquals("Coast Armor Trim", Claims.name(org.bukkit.Material.COAST_ARMOR_TRIM_SMITHING_TEMPLATE));
        assertEquals("Nether Quartz", Claims.name(org.bukkit.Material.QUARTZ));
    }

    @Test void tokensNeverReachTheLog() {
        assertEquals("Your default NuVotifier token is [hidden]", Votifier.redact("Your default NuVotifier token is abc123xyz."));
        assertEquals("Your default Votifier token is [hidden]", Votifier.redact("Your default Votifier token is k9."));
        assertEquals("Loaded token for website: MCSL", Votifier.redact("Loaded token for website: MCSL"));
    }

    @Test void refusedDeliveriesSayWhyWithoutPrivateData() {
        String m = "Unable to process vote from /192.0.2.1:1";
        assertTrue(Votifier.explain(m, new RuntimeException("x", new IllegalStateException("Signature is not valid (invalid token?)"))).contains("wrong token"));
        assertTrue(Votifier.lastRefused().contains("wrong token"));
        assertTrue(Votifier.explain(m, new RuntimeException("Unknown service 'X'")).contains("unknown service name"));
        assertTrue(Votifier.explain(m, new RuntimeException("Not in GZIP format")).contains("port scanner"));
        assertEquals(m, Votifier.explain(m, null));
        assertEquals("vote record -> Vote (from:MCSL username:Alex address:[hidden] timeStamp:1)", Votifier.redact("vote record -> Vote (from:MCSL username:Alex address:203.0.113.9 timeStamp:1)"));
    }

    @Test void bedrockPlayersArePaidWithAndWithoutTheDot() throws Exception {
        UUID kid = new UUID(0, 2535400000000001L), java = UUID.randomUUID();
        votes.loggedIn(kid, ".Xbox_Kid");
        Entry a = vote("Eaglercraft", ".Xbox_Kid", "1"), b = vote("MCSL", "xbox_kid", "1");
        assertEquals(State.GRANTED, state(a)); assertEquals(State.GRANTED, state(b));
        assertEquals(List.of(kid, kid), keys);
        assertEquals(State.DUPLICATE, vote("Eaglercraft", "Xbox_Kid", "2").state(), "with and without the dot is one player");
        votes.loggedIn(java, "Xbox_Kid");
        Entry c = vote("Eaglercraft", "Xbox_Kid", "3");
        assertEquals(java, votes.entry(c.id()).account(), "a Java player's own name always comes first");
        assertEquals(State.INVALID, vote("Eaglercraft", "..Kid", "4").state());
    }

    @Test void cratesBeingDownOnlyDelays() throws Exception {
        up = false;
        votes.loggedIn(ALEX, "Alex");
        Entry e = vote("Eaglercraft", "Alex", "1");
        assertEquals(State.PENDING, e.state());
        up = true; votes.sweep();
        assertEquals(State.PENDING, state(e), "tried again after a minute, not at once");
        now += 61_000; votes.sweep();
        assertEquals(State.GRANTED, state(e));
    }

    /** The server dies after CCCrates paid and before the answer was stored. */
    @Test void aCrashBetweenPayingAndStoringNeverPaysTwice() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        Votes dying = make((id, src) -> { grant(id, src); return new CompletableFuture<>(); });
        Entry e = dying.receive("Eaglercraft", "Alex", "1");
        assertEquals(State.PENDING, e.state());
        db.close(); open();
        votes.sweep();
        assertEquals(State.GRANTED, state(e));
        assertEquals(1, keys.size());
    }

    @Test void theExactSpellingWinsOverALookalike() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        now += HOUR;
        votes.loggedIn(LOWER, "alex");
        vote("Eaglercraft", "Alex", "1");
        assertEquals(List.of(ALEX), keys);
        assertEquals(LOWER, votes.account("ALEX").id(), "no exact match: the latest login");
    }

    @Test void unknownServicesAreNeverPaidUntilTheOwnerAddsThem() throws Exception {
        votes.loggedIn(ALEX, "Alex");
        Entry e = vote("TestVote", "Alex", "1");
        assertEquals(State.UNKNOWN, e.state());
        assertEquals(0, votes.retry());
        assertTrue(keys.isEmpty());
        settings = new Votes.Settings(List.of(new Site("t", "T", "https://t", List.of("testvote"), 23, true, "PAPER", "")), 60, 500);
        assertEquals(1, votes.retry());
        assertEquals(State.GRANTED, state(e));
    }

    @Test void refusedVotesWaitForTheOwner() throws Exception {
        denied = true;
        votes.loggedIn(ALEX, "Alex");
        Entry e = vote("Eaglercraft", "Alex", "1");
        assertEquals(State.FAILED, e.state());
        denied = false; now += HOUR; votes.sweep();
        assertEquals(State.FAILED, state(e));
        votes.retry();
        assertEquals(State.GRANTED, state(e));
    }

    @Test void sitesWithoutRewardsOnlyCount() throws Exception {
        settings = settings(false, 500);
        votes.loggedIn(ALEX, "Alex");
        assertEquals(State.COUNTED, vote("Eaglercraft", "Alex", "1").state());
        assertTrue(keys.isEmpty());
    }

    @Test void badNamesAndFloodsAreStopped() throws Exception {
        assertEquals(State.INVALID, vote("Eaglercraft", "a b'; DROP TABLE vote;--", "1").state());
        assertEquals(State.INVALID, vote("Eaglercraft", "", "1").state());
        assertEquals(State.INVALID, votes.receive(null, null, null).state());
        settings = settings(true, 5);
        assertEquals(State.PENDING, vote("Eaglercraft", "One", "1").state());
        assertEquals(State.PENDING, vote("Eaglercraft", "Two", "1").state());
        assertNull(vote("Eaglercraft", "Three", "1"));
        now += HOUR;
        assertNotNull(vote("Eaglercraft", "Three", "1"));
    }

    @Test void unclaimedVotesExpire() throws Exception {
        Entry e = vote("Eaglercraft", "Ghost", "1");
        now += 59 * DAY; votes.sweep();
        assertEquals(State.PENDING, state(e));
        now += 2 * DAY; votes.sweep();
        assertEquals(State.EXPIRED, state(e));
    }

    @Test void weeksStartOnMondayInPacificTime() {
        assertEquals(Instant.parse("2026-12-21T08:00:00Z").toEpochMilli(), Votes.weekStart(now, 0));
        assertEquals(Instant.parse("2026-12-28T08:00:00Z").toEpochMilli(), Votes.weekStart(now, 1));
        assertEquals(Instant.parse("2026-03-09T07:00:00Z").toEpochMilli(), Votes.weekStart(Instant.parse("2026-03-08T12:00:00Z").toEpochMilli(), 1), "across the clock change");
    }

    private static final String NV = "# note\nhost: 0.0.0.0\nport: 8192\ntokens:\n  # Default token\n  default: abc\n\nforwarding:\n  method: none\n";

    @Test void aNewTokenChangesOnlyItsOwnLine() {
        String a = Votifier.withToken(NV, "Eaglercraft", "t1");
        assertTrue(a.contains("  'Eaglercraft': 't1'\n") && a.contains("  default: abc\n") && a.contains("# Default token"));
        String b = Votifier.withToken(a, "Eaglercraft", "t2");
        assertFalse(b.contains("t1"));
        assertEquals(a.replace("t1", "t2"), b);
        String c = Votifier.withToken(b, "minecraft-server-list.com", "t3");
        assertTrue(c.contains("'minecraft-server-list.com': 't3'") && c.contains("'t2'"));
        assertEquals(NV.replace("default: abc", "'default': 't4'"), Votifier.withToken(NV, "default", "t4"));
        assertNull(Votifier.withToken("host: x\n", "default", "t"), "no tokens section");
    }
}
