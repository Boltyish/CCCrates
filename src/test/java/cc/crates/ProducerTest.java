package cc.crates;

import static org.junit.jupiter.api.Assertions.*;

import cc.crates.api.GrantRequest;
import cc.crates.api.GrantResult.Status;
import cc.crates.api.ProducerRegistration;
import cc.crates.api.RewardRealm;
import cc.crates.realm.RealmGate;
import cc.crates.service.ProducerManager;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Mock-provider tests for the CCIS producer contract: missing, disabled, incompatible, unhealthy, vanished producers. */
class ProducerTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    static ProducerManager manager(Kit k) {
        RealmGate gate = new RealmGate(Map.of(), Set.of(), Set.of());
        return new ProducerManager(k.service, () -> k.settings, () -> gate, k.clock);
    }

    static void enable(org.bukkit.configuration.file.YamlConfiguration y, String producer) {
        y.set("producers." + producer + ".enabled", true);
    }

    @Test
    void installedButUnconfiguredOrDisabledProducerUnlocksNothing() throws Exception {
        Kit k = new Kit();
        ProducerManager m = manager(k);
        assertEquals(ProducerRegistration.Status.NOT_CONFIGURED, m.register("SomeRandomPlugin", 1, () -> true).status());
        assertEquals(ProducerRegistration.Status.DISABLED, m.register("CCRewards", 1, () -> true).status());
    }

    @Test
    void incompatibleApiVersionIsRejectedWithoutCrashing() throws Exception {
        Kit k = new Kit(y -> enable(y, "CCRewards"));
        ProducerManager m = manager(k);
        assertEquals(ProducerRegistration.Status.INCOMPATIBLE_VERSION, m.register("CCRewards", 2, () -> true).status());
        assertEquals(ProducerRegistration.Status.INCOMPATIBLE_VERSION, m.register("CCRewards", 0, () -> true).status());
        assertTrue(m.register("CCRewards", 1, () -> true).ok());
    }

    @Test
    void keySourceMustBeExplicitlyEnabledToo() throws Exception {
        Kit k = new Kit(y -> enable(y, "CCRewards"));
        ProducerManager m = manager(k);
        var h = m.register("CCRewards", 1, () -> true).handle();
        assertEquals(Status.UNAVAILABLE, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "week-1").join().status());
        k.reconfigure(y -> {
            enable(y, "CCRewards");
            Kit.enableSource("daily").accept(y);
        });
        assertEquals(Status.GRANTED, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "week-1").join().status());
        assertEquals(Status.ALREADY_GRANTED, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "week-1").join().status());
        assertEquals(1, m.balance(A, RewardRealm.SURVIVAL, "daily").join());
    }

    @Test
    void retryAfterUnavailableNeverDoubleMints() throws Exception {
        AtomicBoolean healthy = new AtomicBoolean(false);
        Kit k = new Kit(y -> {
            enable(y, "CCRewards");
            Kit.enableSource("daily").accept(y);
        });
        ProducerManager m = manager(k);
        var h = m.register("CCRewards", 1, healthy::get).handle();
        assertEquals(Status.UNAVAILABLE, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "w1").join().status());
        assertEquals(0, m.balance(A, RewardRealm.SURVIVAL, "daily").join());
        healthy.set(true);
        assertEquals(Status.GRANTED, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "w1").join().status());
        assertEquals(Status.ALREADY_GRANTED, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "w1").join().status());
        assertEquals(1, m.balance(A, RewardRealm.SURVIVAL, "daily").join());
        // throwing health check is treated as unhealthy
        var bad = m.register("CCRewards", 1, () -> {
            throw new IllegalStateException("boom");
        }).handle();
        assertEquals(Status.UNAVAILABLE, bad.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "w2").join().status());
    }

    @Test
    void producersCannotGrantOutsideTheirRealmOrCrates() throws Exception {
        Kit k = new Kit(y -> {
            enable(y, "CCRewards");
            Kit.enableSource("daily", "rare", "oneblock:daily").accept(y);
        });
        var h = manager(k).register("CCRewards", 1, () -> true).handle();
        assertEquals(Status.DENIED, h.grantKey(A, RewardRealm.SURVIVAL, "rare", 1, "e1").join().status(), "not in producer crate list");
        assertEquals(Status.DENIED, h.grantKey(A, RewardRealm.SURVIVAL, "common", 1, "e2").join().status(), "internal crate");
        assertEquals(Status.DENIED, h.grantKey(A, RewardRealm.SURVIVAL, "oneblock:daily", 1, "e3").join().status(), "cross-realm id");
        // OneBlock disabled / unverified => unavailable even though the producer allows the realm
        assertEquals(Status.UNAVAILABLE, h.grantKey(A, RewardRealm.ONEBLOCK, "oneblock:daily", 1, "e4").join().status());
    }

    @Test
    void oneBlockNeedsRealmEnabledAndIsolationVerified() throws Exception {
        Kit unverified = new Kit(y -> {
            enable(y, "CCOneBlock");
            Kit.enableSource("oneblock:builder").accept(y);
            y.set("realms.oneblock.enabled", true);
        });
        var h1 = manager(unverified).register("CCOneBlock", 1, () -> true).handle();
        assertEquals(Status.UNAVAILABLE, h1.grantKey(A, RewardRealm.ONEBLOCK, "oneblock:builder", 1, "b1").join().status());
        assertFalse(unverified.settings.warnings().isEmpty());
        Kit verified = new Kit(y -> {
            enable(y, "CCOneBlock");
            Kit.enableSource("oneblock:builder").accept(y);
            y.set("realms.oneblock.enabled", true);
            y.set("realms.oneblock.isolation-verified", true);
        });
        var h2 = manager(verified).register("CCOneBlock", 1, () -> true).handle();
        assertEquals(Status.GRANTED, h2.grantKey(A, RewardRealm.ONEBLOCK, "oneblock:builder", 1, "b1").join().status());
        assertEquals(Status.DENIED, h2.grantKey(A, RewardRealm.SURVIVAL, "common", 1, "b2").join().status());
    }

    @Test
    void seasonalCratesNeedAnActiveConfiguredEventWindow() throws Exception {
        Kit k = new Kit(y -> {
            enable(y, "CCChristmas");
            Kit.enableSource("present").accept(y);
        });
        var h = manager(k).register("CCChristmas", 1, () -> true).handle();
        GrantRequest req = new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "hunt-5", "frostfall-2026");
        assertEquals(Status.UNAVAILABLE, h.grantKey(req).join().status(), "event window disabled by default");
        k.reconfigure(y -> {
            enable(y, "CCChristmas");
            Kit.enableSource("present").accept(y);
            y.set("events.frostfall-2026.enabled", true);
        });
        // clock is 2026-12-09 inside 12-05..01-03
        assertEquals(Status.GRANTED, h.grantKey(req).join().status());
        assertEquals(Status.UNAVAILABLE, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "hunt-6", "unknown-event")).join().status());
        assertEquals(Status.UNAVAILABLE, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "hunt-7", null)).join().status());
        k.clock.set(java.time.Instant.parse("2027-01-04T20:00:00Z"));
        assertEquals(Status.UNAVAILABLE, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "hunt-8", "frostfall-2026")).join().status());
        // weekly cap 3 for present; separate across event weeks
        k.clock.set(java.time.Instant.parse("2026-12-10T20:00:00Z"));
        assertEquals(Status.GRANTED, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "q1", "frostfall-2026")).join().status());
        assertEquals(Status.GRANTED, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "q2", "frostfall-2026")).join().status());
        assertEquals(Status.CAP_REACHED, h.grantKey(new GrantRequest(A, RewardRealm.SURVIVAL, "present", 1, "q3", "frostfall-2026")).join().status());
    }

    @Test
    void producerDisappearingMidFlightFailsClosedAndHandlesGoStale() throws Exception {
        Kit k = new Kit(y -> {
            enable(y, "CCRewards");
            Kit.enableSource("daily").accept(y);
        });
        ProducerManager m = manager(k);
        var h = m.register("CCRewards", 1, () -> true).handle();
        assertTrue(h.isActive());
        k.reconfigure(y -> Kit.enableSource("daily").accept(y)); // owner disabled the producer and reloaded
        assertEquals(Status.UNAVAILABLE, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "x").join().status());
        k.reconfigure(y -> {
            enable(y, "CCRewards");
            Kit.enableSource("daily").accept(y);
        });
        var again = m.register("CCRewards", 1, () -> true).handle();
        assertFalse(h.isActive(), "re-registration supersedes the old handle");
        assertEquals(Status.UNAVAILABLE, h.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "x").join().status());
        assertEquals(Status.GRANTED, again.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "x").join().status());
        m.shutdown();
        assertEquals(Status.UNAVAILABLE, again.grantKey(A, RewardRealm.SURVIVAL, "daily", 1, "y").join().status());
        assertEquals(0, m.balance(A, RewardRealm.SURVIVAL, "daily").join(), "balance queries after shutdown are inert");
        assertEquals(ProducerRegistration.Status.UNAVAILABLE, m.register("CCRewards", 1, () -> true).status());
    }

    /** Server list votes and Endgame event keys use the same crate, but never each other's allowance. */
    @Test
    void uncappedProducerNeitherUsesNorFillsTheSharedCaps() throws Exception {
        java.util.function.Consumer<org.bukkit.configuration.file.YamlConfiguration> cfg = y -> {
            for (String p : new String[] {"CCVotes", "CCEndgame"}) {
                y.set("producers." + p + ".enabled", true);
                y.set("producers." + p + ".realms", java.util.List.of("SURVIVAL"));
                y.set("producers." + p + ".crates", java.util.List.of("vote"));
            }
            y.set("producers.CCVotes.uncapped", true);
            y.set("producers.CCVotes.note", java.util.List.of("vote"));
            Kit.enableSource("vote", "event").accept(y);
            y.set("caps.survival-weekly-aggregate", 1);
        };
        Kit k = new Kit(cfg);
        ProducerManager m = manager(k);
        var votes = m.register("CCVotes", 1, () -> true).handle();
        var endgame = m.register("CCEndgame", 1, () -> true).handle();
        assertEquals("[vote] none for these, 1/week from other sources", rules(k, "vote"));
        for (int i = 1; i <= 30; i++) {
            assertEquals(Status.GRANTED, votes.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "v" + i).join().status());
        }
        assertEquals(Status.ALREADY_GRANTED, votes.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "v1").join().status());
        assertEquals(Status.GRANTED, endgame.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "poll").join().status(), "votes used nothing of the shared cap");
        assertEquals(Status.CAP_REACHED, endgame.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "test").join().status(), "Endgame keeps its own limit");
        assertEquals(Status.GRANTED, votes.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "v31").join().status(), "and the other way round");
        assertEquals(32, m.balance(A, RewardRealm.SURVIVAL, "vote").join());
        k.reconfigure(cfg.andThen(y -> y.set("producers.CCVotes.uncapped", "maybe")));
        assertEquals(1, k.settings.warnings().size());
        assertEquals(Status.CAP_REACHED, votes.grantKey(A, RewardRealm.SURVIVAL, "vote", 1, "v32").join().status(), "invalid = shared caps");
        assertEquals("[vote] 1/week", rules(k, "vote"));
        assertEquals("1/week", new Kit().service.rules(new Kit().service.catalog().get("vote")).limit(), "without CCVotes: as before");
    }

    private static String rules(Kit k, String crate) {
        var r = k.service.rules(k.service.catalog().get(crate));
        return r.earn() + " " + r.limit();
    }

    @Test
    void invalidRequestsAreRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new GrantRequest(A, RewardRealm.SURVIVAL, "common", 0, "e", null));
        assertThrows(IllegalArgumentException.class, () -> new GrantRequest(A, RewardRealm.SURVIVAL, "common", 99, "e", null));
        assertThrows(IllegalArgumentException.class, () -> new GrantRequest(A, RewardRealm.SURVIVAL, "common", 1, " ", null));
        assertThrows(NullPointerException.class, () -> new GrantRequest(null, RewardRealm.SURVIVAL, "common", 1, "e", null));
        assertEquals(java.util.Optional.empty(), RewardRealm.parse("lobby"));
    }

    @Test
    void adminGrantsEnforceCapsByDefaultAndOverrideNeedsConfig() throws Exception {
        Kit k = new Kit();
        ProducerManager m = manager(k);
        // owner grants obey the same gates: nothing mints until the owner enabled that crate's key source ...
        assertEquals(Status.UNAVAILABLE, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "warrior", 1, null, false).join().status());
        // ... and seasonal crates stay locked (crate disabled, no event window) even for the owner
        assertEquals(Status.UNAVAILABLE, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "frostfall", 1, "frostfall-2026", false).join().status());
        k.reconfigure(Kit.enableSource("warrior"));
        assertEquals(Status.GRANTED, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "warrior", 1, null, false).join().status());
        assertEquals(Status.CAP_REACHED, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "warrior", 1, null, false).join().status());
        assertEquals(Status.DENIED, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "warrior", 1, null, true).join().status());
        k.reconfigure(Kit.enableSource("warrior").andThen(y -> y.set("caps.allow-admin-override", true)));
        assertEquals(Status.GRANTED, m.adminGrant("owner", A, RewardRealm.SURVIVAL, "warrior", 1, null, true).join().status());
        // OneBlock cannot be minted while its realm is disabled, even by the owner
        assertEquals(Status.UNAVAILABLE, m.adminGrant("owner", A, RewardRealm.ONEBLOCK, "oneblock:starter", 1, null, false).join().status());
        assertFalse(m.internalGrant(A, RewardRealm.SURVIVAL, "miner", "x").join().minted(), "internal source disabled by default");
    }
}
