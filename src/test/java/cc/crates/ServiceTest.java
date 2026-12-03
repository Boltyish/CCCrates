package cc.crates;

import static org.junit.jupiter.api.Assertions.*;

import cc.crates.api.GrantResult;
import cc.crates.api.GrantResult.Status;
import cc.crates.api.RewardRealm;
import cc.crates.db.Database;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import cc.crates.service.CrateService;
import cc.crates.service.CrateService.InternalGrant;
import cc.crates.service.CrateService.OpenResult;
import cc.crates.service.RandomSource;
import cc.crates.service.Settings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServiceTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    static InternalGrant g(UUID acc, String crate, String src) {
        return new InternalGrant(acc, RewardRealm.SURVIVAL, crate, 1, "internal", src, null, null, true, CrateService.KIND_GRANT);
    }

    static InternalGrant scoped(UUID acc, String crate, String src, String scope) {
        return new InternalGrant(acc, RewardRealm.SURVIVAL, crate, 1, "test", src, scope, null, true, CrateService.KIND_GRANT);
    }

    @Test
    void grantIsIdempotentPerProducerAndSourceEvent() throws Exception {
        Kit k = new Kit();
        assertEquals(Status.GRANTED, k.service.grant(g(A, "common", "e1")).join().status());
        assertEquals(Status.ALREADY_GRANTED, k.service.grant(g(A, "common", "e1")).join().status());
        assertEquals(1, k.service.balance(A, RewardRealm.SURVIVAL, "common").join());
        // a different producer using the same event id is a different entitlement (and counts against the same caps)
        InternalGrant other = new InternalGrant(A, RewardRealm.SURVIVAL, "common", 1, "other", "e1", null, null, true, "GRANT");
        assertEquals(Status.GRANTED, k.service.grant(other).join().status());
    }

    @Test
    void perCrateWeeklyCapResetsAtPacificMonday() throws Exception {
        Kit k = new Kit();
        k.clock.set(Instant.parse("2026-12-14T07:59:59Z")); // Sunday 23:59:59 PST
        for (int i = 0; i < 4; i++) {
            assertEquals(Status.GRANTED, k.service.grant(g(A, "common", "c" + i)).join().status());
        }
        assertEquals(Status.CAP_REACHED, k.service.grant(g(A, "common", "c4")).join().status());
        k.clock.set(Instant.parse("2026-12-14T08:00:00Z")); // Monday 00:00 PST
        assertEquals(Status.GRANTED, k.service.grant(g(A, "common", "c4")).join().status(), "same event may mint once the cap allows");
    }

    @Test
    void weeklyBoundaryIsDstSafe() throws Exception {
        Kit k = new Kit();
        // DST starts 2027-03-14 (Sunday). Monday 2027-03-15 00:00 PDT = 07:00Z
        k.clock.set(Instant.parse("2027-03-15T06:59:59Z"));
        assertEquals(Status.GRANTED, k.service.grant(g(A, "warrior", "w1")).join().status());
        assertEquals(Status.CAP_REACHED, k.service.grant(g(A, "warrior", "w2")).join().status());
        k.clock.set(Instant.parse("2027-03-15T07:00:00Z"));
        assertEquals(Status.GRANTED, k.service.grant(g(A, "warrior", "w2")).join().status());
    }

    @Test
    void aggregateFiveKeysAndOneHighTierPerWeek() throws Exception {
        Kit k = new Kit();
        String[] ids = {"common", "common", "rare", "miner", "farmer"};
        for (int i = 0; i < ids.length; i++) {
            assertEquals(Status.GRANTED, k.service.grant(g(A, ids[i], "a" + i)).join().status(), ids[i]);
        }
        GrantResult sixth = k.service.grant(g(A, "builder", "a6")).join();
        assertEquals(Status.CAP_REACHED, sixth.status());
        assertTrue(sixth.detail().contains("regular Survival keys"));
        // fresh account: high-tier limit of 1
        assertEquals(Status.GRANTED, k.service.grant(g(B, "epic", "h1")).join().status());
        GrantResult second = k.service.grant(g(B, "legendary", "h2")).join();
        assertEquals(Status.CAP_REACHED, second.status());
        assertTrue(second.detail().contains("high-tier"));
        // a different account is unaffected
        assertEquals(Status.GRANTED, k.service.grant(g(UUID.randomUUID(), "epic", "h3")).join().status());
    }

    @Test
    void dailyAndSeasonalAreSeparateFromAggregate() throws Exception {
        Kit k = new Kit();
        for (int i = 0; i < 5; i++) {
            assertEquals(Status.GRANTED, k.service.grant(g(A, i < 3 ? "common" : "rare", "r" + i)).join().status());
        }
        assertEquals(Status.GRANTED, k.service.grant(g(A, "daily", "d1")).join().status());
        assertEquals(Status.CAP_REACHED, k.service.grant(g(A, "daily", "d2")).join().status());
        assertEquals(Status.GRANTED, k.service.grant(scoped(A, "present", "p1", "frostfall-2026")).join().status());
    }

    @Test
    void eventSeasonMilestoneScopesRequireAnId() throws Exception {
        Kit k = new Kit();
        assertEquals(Status.DENIED, k.service.grant(g(A, "event", "x1")).join().status());
        assertEquals(Status.GRANTED, k.service.grant(scoped(A, "event", "x1", "spring")).join().status());
        assertEquals(Status.CAP_REACHED, k.service.grant(scoped(A, "event", "x2", "spring")).join().status());
        assertEquals(Status.GRANTED, k.service.grant(scoped(A, "event", "x3", "summer")).join().status());
        // Santa's: 2/event
        assertEquals(Status.GRANTED, k.service.grant(scoped(A, "santas", "s1", "frostfall-2026")).join().status());
        assertEquals(Status.GRANTED, k.service.grant(scoped(A, "santas", "s2", "frostfall-2026")).join().status());
        assertEquals(Status.CAP_REACHED, k.service.grant(scoped(A, "santas", "s3", "frostfall-2026")).join().status());
        // monthly 1/month
        assertEquals(Status.GRANTED, k.service.grant(g(A, "monthly", "m1")).join().status());
        k.clock.set(Instant.parse("2026-12-31T20:00:00Z"));
        assertEquals(Status.CAP_REACHED, k.service.grant(g(A, "monthly", "m2")).join().status());
        k.clock.set(Instant.parse("2027-01-01T20:00:00Z"));
        assertEquals(Status.GRANTED, k.service.grant(g(A, "monthly", "m2")).join().status());
    }

    @Test
    void realmsAreIsolatedInKeysAndCaps() throws Exception {
        Kit k = new Kit();
        assertEquals(Status.DENIED, k.service.grant(new InternalGrant(A, RewardRealm.ONEBLOCK, "common", 1, "x", "e", null, null, true, "GRANT")).join().status());
        assertEquals(Status.DENIED, k.service.grant(new InternalGrant(A, RewardRealm.SURVIVAL, "oneblock:builder", 1, "x", "e", null, null, true, "GRANT")).join().status());
        assertEquals(Status.GRANTED, k.service.grant(new InternalGrant(A, RewardRealm.ONEBLOCK, "oneblock:builder", 1, "x", "e", null, null, true, "GRANT")).join().status());
        assertEquals(Status.CAP_REACHED, k.service.grant(new InternalGrant(A, RewardRealm.ONEBLOCK, "oneblock:miner", 1, "x", "e2", null, null, true, "GRANT")).join().status(),
                "OneBlock ordinary themed sources share 1/week");
        assertEquals(Status.GRANTED, k.service.grant(new InternalGrant(A, RewardRealm.ONEBLOCK, "oneblock:daily", 1, "x", "e3", null, null, true, "GRANT")).join().status());
        assertTrue(k.service.balances(new Scope(A, RewardRealm.SURVIVAL)).join().isEmpty(), "OneBlock keys never appear in Survival");
        assertEquals(2, k.service.balances(new Scope(A, RewardRealm.ONEBLOCK)).join().size());
        // a Survival open of a OneBlock id is an unknown crate in that realm
        assertEquals(OpenResult.Status.UNKNOWN_CRATE, k.service.open(new Scope(A, RewardRealm.SURVIVAL), "oneblock:builder", false).join().status());
    }

    @Test
    void adminRemovalNeverFreesCap() throws Exception {
        Kit k = new Kit();
        assertEquals(Status.GRANTED, k.service.grant(g(A, "warrior", "w1")).join().status());
        assertTrue(k.service.adminTake(A, RewardRealm.SURVIVAL, "warrior", 1, "owner").join());
        assertEquals(0, k.service.balance(A, RewardRealm.SURVIVAL, "warrior").join());
        assertEquals(Status.CAP_REACHED, k.service.grant(g(A, "warrior", "w2")).join().status());
        assertFalse(k.service.adminTake(A, RewardRealm.SURVIVAL, "warrior", 1, "owner").join(), "cannot go negative");
    }

    @Test
    void openingConsumesOneKeyAndPersistsImmutableOutcome() throws Exception {
        List<Integer> rolls = new ArrayList<>(List.of(0, 27, 28, 99));
        Kit k = new Kit(c -> { }, bound -> rolls.remove(0));
        Scope s = new Scope(A, RewardRealm.SURVIVAL);
        for (int i = 0; i < 4; i++) {
            k.service.adminGrantForTest(A, "legendary", i);
        }
        String[] expected = {"01", "01", "02", "08"};
        for (String e : expected) {
            OpenResult r = k.service.open(s, "legendary", false).join();
            assertEquals(OpenResult.Status.OPENED, r.status());
            assertEquals(e, r.claim().outcome().id());
            assertEquals(Claim.State.PENDING, r.claim().state());
        }
        assertEquals(OpenResult.Status.NO_KEY, k.service.open(s, "legendary", false).join().status());
        List<Claim> pending = k.service.claims(s, Claim.State.PENDING).join();
        assertEquals(4, pending.size());
        assertEquals(1, pending.get(0).outcome().items().size());
        // claims of another realm are invisible
        assertTrue(k.service.claims(new Scope(A, RewardRealm.ONEBLOCK), Claim.State.PENDING).join().isEmpty());
    }

    @Test
    void guaranteedOptionOnlyWorksWhenOwnerEnabledIt() throws Exception {
        RandomSource always99 = b -> 99;
        Kit off = new Kit(c -> { }, always99);
        off.service.adminGrantForTest(A, "rare", 0);
        assertEquals("08", off.service.open(new Scope(A, RewardRealm.SURVIVAL), "rare", true).join().claim().outcome().id());
        Kit on = new Kit(c -> c.set("selection.guaranteed-option", true), always99);
        on.service.adminGrantForTest(A, "rare", 0);
        assertEquals("01", on.service.open(new Scope(A, RewardRealm.SURVIVAL), "rare", true).join().claim().outcome().id());
    }

    @Test
    void oddsOverManyRollsMatchWeights() throws Exception {
        Kit k = new Kit();
        int[] counts = new int[8];
        var def = k.catalog.get("common");
        for (int i = 0; i < 200_000; i++) {
            counts[Integer.parseInt(k.service.selectForTest(def).id()) - 1]++;
        }
        int[] w = {28, 22, 18, 12, 9, 6, 4, 1};
        for (int i = 0; i < 8; i++) {
            assertEquals(w[i] / 100.0, counts[i] / 200_000.0, 0.01, "outcome " + (i + 1));
        }
    }

    @Test
    void crashRecoveryMarksInterruptedDeliveriesUncertainNeverRedelivers() throws Exception {
        Kit k = new Kit();
        Scope s = new Scope(A, RewardRealm.SURVIVAL);
        k.service.adminGrantForTest(A, "rare", 0);
        Claim claim = k.service.open(s, "rare", false).join().claim();
        assertTrue(k.service.transition(s, claim.id(), Claim.State.PENDING, Claim.State.DELIVERING, null).join());
        assertFalse(k.service.transition(s, claim.id(), Claim.State.PENDING, Claim.State.DELIVERING, null).join(), "CAS");
        // simulated crash: restart
        assertEquals(1, k.service.recoverOnStartup().join());
        assertTrue(k.service.claims(s, Claim.State.PENDING).join().isEmpty());
        assertEquals(1, k.service.claims(s, Claim.State.UNCERTAIN).join().size());
        assertEquals(1, k.service.uncertainClaims().join().size());
        // wrong realm cannot transition
        assertFalse(k.service.transition(new Scope(A, RewardRealm.ONEBLOCK), claim.id(), Claim.State.UNCERTAIN, Claim.State.PENDING, null).join());
        // owner reconciliation is explicit
        assertTrue(k.service.resolveUncertain(claim.id(), Claim.State.PENDING, "owner").join());
        assertEquals(1, k.service.claims(s, Claim.State.PENDING).join().size());
        assertFalse(k.service.resolveUncertain(claim.id(), Claim.State.VOID, "owner").join(), "only UNCERTAIN claims can be reconciled");
        assertFalse(k.service.recentAudit(A, 20).join().isEmpty());
    }

    @Test
    void accountNamesResolveOnlyWhenUnambiguous() throws Exception {
        Kit k = new Kit();
        k.service.touchAccount(A, "Alice").join();
        k.service.touchAccount(B, "Bob").join();
        assertEquals(A, k.service.resolveName("alice").join().orElseThrow().account());
        assertTrue(k.service.resolveName("nobody").join().isEmpty());
        UUID c = UUID.randomUUID();
        k.service.touchAccount(c, "BOB").join();
        assertTrue(k.service.resolveName("bob").join().isEmpty(), "ambiguous names must not resolve");
    }

    @Test
    void simultaneousGrantsOnSeparateConnectionsNeverDoubleMint(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("c.db");
        ExecutorService pool = Executors.newFixedThreadPool(8);      // callers
        ExecutorService dbPool = Executors.newFixedThreadPool(4);    // database work, separate so callers cannot starve it
        Database d1 = Database.open(file, dbPool, null);
        Database d2 = Database.open(file, dbPool, null);
        Kit k = new Kit();
        CrateService s1 = new CrateService(d1, k.catalog, () -> k.settings, k.clock, RandomSource.secure());
        CrateService s2 = new CrateService(d2, k.catalog, () -> k.settings, k.clock, RandomSource.secure());
        // same source event from many threads and both connections
        List<Future<GrantResult>> same = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final CrateService svc = i % 2 == 0 ? s1 : s2;
            same.add(pool.submit(() -> svc.grant(g(A, "rare", "SAME")).get()));
        }
        int minted = 0;
        for (Future<GrantResult> f : same) {
            if (f.get().status() == Status.GRANTED) {
                minted++;
            }
        }
        assertEquals(1, minted);
        // distinct source events racing for a 4/week cap
        List<Future<GrantResult>> racing = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final CrateService svc = i % 2 == 0 ? s1 : s2;
            final int n = i;
            racing.add(pool.submit(() -> svc.grant(g(B, "common", "R" + n)).get()));
        }
        AtomicInteger ok = new AtomicInteger();
        for (Future<GrantResult> f : racing) {
            if (f.get().status() == Status.GRANTED) {
                ok.incrementAndGet();
            }
        }
        assertEquals(4, ok.get(), "common is capped at 4/week no matter how many threads race");
        assertEquals(4, s1.balance(B, RewardRealm.SURVIVAL, "common").join());
        pool.shutdown();
        dbPool.shutdown();
        d1.close();
        d2.close();
    }

    @Test
    void databaseMigrationRunsOnCopiesAndRefusesNewerSchemas(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("live.db");
        Database d = Database.open(file, Runnable::run, null);
        Kit k = new Kit();
        CrateService s = new CrateService(d, k.catalog, () -> k.settings, k.clock, RandomSource.secure());
        s.grant(g(A, "rare", "m1")).join();
        d.close();
        Path copy = dir.resolve("copy.db");
        Files.copy(file, copy);
        Database reopened = Database.open(copy, Runnable::run, null);
        CrateService s2 = new CrateService(reopened, k.catalog, () -> k.settings, k.clock, RandomSource.secure());
        assertEquals(1, s2.balance(A, RewardRealm.SURVIVAL, "rare").join());
        reopened.tx(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA user_version=" + (Database.CURRENT_VERSION + 5));
            }
            return null;
        });
        reopened.close();
        assertThrows(java.sql.SQLException.class, () -> Database.open(copy, Runnable::run, null));
        // an empty pre-existing file migrates cleanly
        Path empty = dir.resolve("empty.db");
        Files.createFile(empty);
        Database.open(empty, Runnable::run, null).close();
    }
}
