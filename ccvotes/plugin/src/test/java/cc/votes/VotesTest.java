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

/** The vote ledger against a real SQLite file and a stand-in for CCCrates that behaves like its producer API: idempotent, with a weekly ceiling. */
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
    private int ceiling = 16;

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
    private Votes make(Votes.Keys k) { return new Votes(db, () -> settings, k, settled::add, () -> now, Logger.getLogger("test")); }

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

    @Test void oneKeyPerVotePerListingEvery24Hours() throws Exception {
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

    @Test void aVoteAboveTheCeilingIsSavedNotLost() throws Exception {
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

    @Test void tokensNeverReachTheLog() {
        assertEquals("Your default NuVotifier token is [hidden]", Votifier.redact("Your default NuVotifier token is abc123xyz."));
        assertEquals("Your default Votifier token is [hidden]", Votifier.redact("Your default Votifier token is k9."));
        assertEquals("Loaded token for website: MCSL", Votifier.redact("Loaded token for website: MCSL"));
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
