package cc.crates;

import static org.junit.jupiter.api.Assertions.*;

import cc.crates.api.RewardRealm;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.challenge.ChallengeEngine.Status;
import cc.crates.challenge.Metric;
import cc.crates.challenge.ObjectivesConfig;
import cc.crates.realm.RealmGate;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.ProducerManager;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ChallengeEngineTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final Scope S = new Scope(A, RewardRealm.SURVIVAL);

    static final Consumer<YamlConfiguration> ON = y -> {
        y.set("challenges.enabled", true);
        Kit.enableSource("miner", "farmer", "builder", "hunter", "explorer", "common", "rare", "epic", "champion", "warrior",
                "berserker", "guardian", "archer", "alchemist", "enchanter", "legendary", "mythic", "weekly", "monthly", "mystery",
                "inferno", "void", "frostbite", "nightmare", "treasure", "lifesteal").accept(y);
    };

    record Rig(Kit kit, ChallengeEngine engine, ProducerManager producers) {
    }

    static Rig rig(Consumer<YamlConfiguration> tweak) throws Exception {
        return rig(tweak, "/objectives.json");
    }

    static Rig rig(Consumer<YamlConfiguration> tweak, String objectives) throws Exception {
        Kit k = new Kit(tweak);
        RealmGate gate = new RealmGate(Map.of(), Set.of(), Set.of());
        ProducerManager pm = new ProducerManager(k.service, () -> k.settings, () -> gate, k.clock);
        ObjectivesConfig cfg = ObjectivesConfig.load(new InputStreamReader(ChallengeEngineTest.class.getResourceAsStream(objectives),
                StandardCharsets.UTF_8), id -> k.catalog.get(id) != null);
        return new Rig(k, new ChallengeEngine(k.db, cfg, k.service, pm, () -> k.settings, k.clock, p -> false), pm);
    }

    static void add(Rig r, Metric m, int n) {
        Map<Metric, Integer> d = new EnumMap<>(Metric.class);
        d.put(m, n);
        r.engine.record(S, d).join();
    }

    static void complete(Rig r, String... objectives) {
        for (String o : objectives) {
            r.kit.clock.advanceSeconds(1); // real completions never share a millisecond
            switch (o) {
                case "miner_ores" -> add(r, Metric.ORE_MINED, 100);
                case "farmer_crops" -> add(r, Metric.CROP_HARVESTED, 256);
                case "builder_blocks" -> add(r, Metric.BLOCK_PLACED, 256);
                case "hunter_mobs" -> add(r, Metric.HOSTILE_KILL, 50);
                case "explorer_areas" -> add(r, Metric.CHUNK_DISCOVERED, 5);
                case "warrior_sword" -> add(r, Metric.KILL_SWORD, 40);
                case "berserker_axe" -> add(r, Metric.KILL_AXE, 40);
                case "guardian_shield" -> add(r, Metric.SHIELD_BLOCK, 30);
                case "archer_ranged" -> add(r, Metric.KILL_RANGED, 30);
                case "alchemist_brew" -> add(r, Metric.POTION_BREWED, 12);
                case "enchanter_table" -> add(r, Metric.ENCHANT_TABLE, 5);
                default -> throw new IllegalArgumentException(o);
            }
        }
    }

    @Test
    void doesNothingUntilOwnerEnablesChallenges() throws Exception {
        Rig r = rig(y -> { });
        add(r, Metric.ORE_MINED, 500);
        var snap = r.engine.snapshot(S).join();
        assertFalse(snap.active());
        assertEquals(0, snap.objectives().get(0).progress()[0][0]);
        assertEquals(Status.LOCKED, r.engine.redeemObjective(S, "miner_ores").join().status());
        // OneBlock realm has no internal challenge recipes
        Rig on = rig(ON);
        assertFalse(on.engine.active(RewardRealm.ONEBLOCK));
    }

    @Test
    void progressPersistsAndCompletionCreatesOneEntitlement() throws Exception {
        Rig r = rig(ON);
        add(r, Metric.ORE_MINED, 60);
        assertEquals(60, r.engine.snapshot(S).join().objectives().get(0).progress()[0][0]);
        assertEquals(Status.NOT_COMPLETED, r.engine.redeemObjective(S, "miner_ores").join().status());
        add(r, Metric.ORE_MINED, 40);
        var res = r.engine.redeemObjective(S, "miner_ores").join();
        assertEquals(Status.GRANTED, res.status());
        assertEquals(1, r.kit.service.balance(A, RewardRealm.SURVIVAL, "miner").join());
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "miner_ores").join().status());
        assertEquals(1, r.kit.service.balance(A, RewardRealm.SURVIVAL, "miner").join(), "no duplicate key");
        add(r, Metric.ORE_MINED, 500); // more mining the same week never re-issues
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "miner_ores").join().status());
    }

    @Test
    void weekRolloverResetsCountersButNotHistory() throws Exception {
        Rig r = rig(ON);
        complete(r, "miner_ores");
        r.kit.clock.set(Instant.parse("2026-12-14T08:00:00Z")); // next Pacific Monday
        var snap = r.engine.snapshot(S).join();
        assertEquals(0, snap.objectives().get(0).progress()[0][0]);
        assertEquals(Status.NOT_COMPLETED, r.engine.redeemObjective(S, "miner_ores").join().status(), "last week's completion expired");
        complete(r, "miner_ores");
        assertEquals(Status.GRANTED, r.engine.redeemObjective(S, "miner_ores").join().status());
    }

    @Test
    void overlappingObjectivesShareCountersButEachCompletionIsRedeemedOnce() throws Exception {
        Rig r = rig(ON);
        add(r, Metric.ORE_MINED, 100);
        add(r, Metric.CROP_HARVESTED, 256);
        add(r, Metric.HOSTILE_KILL, 50);
        assertEquals(Status.GRANTED, r.engine.redeemObjective(S, "legendary_week").join().status(), "composite uses the same counters");
        assertEquals(Status.GRANTED, r.engine.redeemObjective(S, "miner_ores").join().status(), "distinct objective, distinct entitlement");
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "legendary_week").join().status());
    }

    @Test
    void progressionConsumesDistinctCompletionsExactlyOnce() throws Exception {
        Rig r = rig(ON);
        complete(r, "miner_ores", "farmer_crops");
        assertEquals(Status.NOT_ENOUGH, r.engine.redeemProgression(S, "common").join().status());
        complete(r, "builder_blocks", "hunter_mobs");
        assertEquals(Status.GRANTED, r.engine.redeemProgression(S, "common").join().status(), "3 of 4 basic completions consumed");
        assertEquals(Status.NOT_ENOUGH, r.engine.redeemProgression(S, "common").join().status(), "only 1 left");
        // the consumed completions can no longer be redeemed directly: first three by completion order are spent
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "miner_ores").join().status());
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "farmer_crops").join().status());
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemObjective(S, "builder_blocks").join().status());
        assertEquals(Status.GRANTED, r.engine.redeemObjective(S, "hunter_mobs").join().status());
        assertEquals(1, r.kit.service.balance(A, RewardRealm.SURVIVAL, "common").join());
    }

    @Test
    void championNeedsCombatAndEpicNeedsAdvanced() throws Exception {
        Rig r = rig(ON);
        complete(r, "alchemist_brew", "enchanter_table", "warrior_sword");
        assertEquals(Status.GRANTED, r.engine.redeemProgression(S, "epic").join().status());
        Rig c = rig(ON);
        complete(c, "alchemist_brew", "enchanter_table", "warrior_sword");
        assertEquals(Status.NOT_ENOUGH, c.engine.redeemProgression(S, "champion").join().status(), "only one combat completion");
        complete(c, "berserker_axe", "archer_ranged");
        assertEquals(Status.GRANTED, c.engine.redeemProgression(S, "champion").join().status());
    }

    @Test
    void cappedRedemptionConsumesNothing() throws Exception {
        Rig r = rig(ON);
        // fill the 5/week regular aggregate with other sources
        for (int i = 0; i < 4; i++) {
            r.producers.adminGrant("owner", A, RewardRealm.SURVIVAL, "common", 1, null, false).join();
        }
        r.producers.adminGrant("owner", A, RewardRealm.SURVIVAL, "rare", 1, null, false).join();
        complete(r, "miner_ores");
        var res = r.engine.redeemObjective(S, "miner_ores").join();
        assertEquals(Status.CAPPED, res.status());
        var view = r.engine.snapshot(S).join().objectives().get(0);
        assertTrue(view.completed());
        assertFalse(view.claimed(), "capped objectives cannot consume completion credit");
        assertEquals(0, r.kit.service.balance(A, RewardRealm.SURVIVAL, "miner").join());
    }

    @Test
    void lockedWhenKeySourceNotEnabledOrProviderMissing() throws Exception {
        Rig r = rig(y -> y.set("challenges.enabled", true)); // no key sources
        complete(r, "miner_ores");
        assertEquals(Status.LOCKED, r.engine.redeemObjective(S, "miner_ores").join().status());
        Rig on = rig(ON);
        add(on, Metric.KILL_LIFESTEAL, 40);
        assertEquals(Status.LOCKED, on.engine.redeemObjective(S, "lifesteal_mobs").join().status(), "needs verified CCLifesteal participation");
        // external-provider crates are not internal sources even if someone tries
        assertEquals(Status.LOCKED, on.engine.redeemMeta(S, "nonsense").join().status());
    }

    @Test
    void weeklyMonthlyAndMysteryMetaObjectives() throws Exception {
        Rig r = rig(ON);
        complete(r, "miner_ores", "builder_blocks", "explorer_areas", "alchemist_brew");
        assertEquals(Status.NOT_COMPLETED, r.engine.redeemMeta(S, "weekly").join().status());
        complete(r, "enchanter_table");
        assertEquals(Status.GRANTED, r.engine.redeemMeta(S, "weekly").join().status());
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemMeta(S, "weekly").join().status());
        assertEquals(Status.NOT_ENOUGH, r.engine.redeemMeta(S, "monthly").join().status());
        // meta recognises completions without consuming them
        assertEquals(Status.GRANTED, r.engine.redeemObjective(S, "miner_ores").join().status());
        // two more distinct weeks inside December
        for (String week : List.of("2026-12-16T20:00:00Z", "2026-12-23T20:00:00Z")) {
            r.kit.clock.set(Instant.parse(week));
            complete(r, "miner_ores", "farmer_crops", "builder_blocks", "hunter_mobs", "warrior_sword");
        }
        var monthly = r.engine.redeemMeta(S, "monthly").join();
        assertEquals(Status.GRANTED, monthly.status(), monthly.detail());
        assertEquals(Status.ALREADY_CLAIMED, r.engine.redeemMeta(S, "monthly").join().status());
        assertEquals(Status.LOCKED, r.engine.redeemMeta(S, "mystery").join().status(), "mystery pool is owner-defined and empty by default");
    }

    @Test
    void mysteryUsesThePublishedRotatingObjective() throws Exception {
        String json = new String(getClass().getResourceAsStream("/objectives.json").readAllBytes(), StandardCharsets.UTF_8)
                .replace("\"pool\": []", "\"pool\": [\"miner_ores\", \"farmer_crops\"]");
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile("obj", ".json");
        java.nio.file.Files.writeString(tmp, json);
        Kit k = new Kit(ON);
        RealmGate gate = new RealmGate(Map.of(), Set.of(), Set.of());
        ProducerManager pm = new ProducerManager(k.service, () -> k.settings, () -> gate, k.clock);
        ObjectivesConfig cfg = ObjectivesConfig.load(java.nio.file.Files.newBufferedReader(tmp), id -> k.catalog.get(id) != null);
        ChallengeEngine e = new ChallengeEngine(k.db, cfg, k.service, pm, () -> k.settings, k.clock, p -> false);
        String published = e.publishedMystery(k.clock.instant());
        assertNotNull(published);
        assertEquals(Status.NOT_COMPLETED, e.redeemMeta(S, "mystery").join().status());
        Map<Metric, Integer> d = new EnumMap<>(Metric.class);
        d.put(published.equals("miner_ores") ? Metric.ORE_MINED : Metric.CROP_HARVESTED, 1000);
        e.record(S, d).join();
        assertEquals(Status.GRANTED, e.redeemMeta(S, "mystery").join().status());
        assertEquals(Status.ALREADY_CLAIMED, e.redeemMeta(S, "mystery").join().status());
        java.nio.file.Files.deleteIfExists(tmp);
    }

    @Test
    void simultaneousRedemptionsMintOnce() throws Exception {
        Rig r = rig(ON);
        complete(r, "miner_ores");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<CompletableFuture<ChallengeEngine.RedeemResult>> fs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            fs.add(CompletableFuture.supplyAsync(() -> r.engine.redeemObjective(S, "miner_ores").join(), pool));
        }
        int granted = 0;
        for (var f : fs) {
            if (f.join().granted()) {
                granted++;
            }
        }
        pool.shutdown();
        assertEquals(1, granted);
        assertEquals(1, r.kit.service.balance(A, RewardRealm.SURVIVAL, "miner").join());
    }

    @Test
    void areaVisitsAndPlacementMarksDedupe() throws Exception {
        Rig r = rig(ON);
        assertTrue(r.engine.markArea(S, "w", 1, 1).join());
        assertFalse(r.engine.markArea(S, "w", 1, 1).join(), "area credited once per account, ever");
        assertTrue(r.engine.markArea(new Scope(UUID.randomUUID(), RewardRealm.SURVIVAL), "w", 1, 1).join());
        r.engine.markPlaced("w", 1, 2, 3).join();
        assertTrue(r.engine.isPlacedMarked("w", 1, 2, 3).join());
        assertTrue(r.engine.consumePlacedMark("w", 1, 2, 3).join());
        assertFalse(r.engine.isPlacedMarked("w", 1, 2, 3).join());
        assertTrue(r.engine.creditPlacementOnce(S, "w", 5, 5, 5).join());
        assertFalse(r.engine.creditPlacementOnce(S, "w", 5, 5, 5).join(), "same location credits once per week");
        r.kit.clock.set(Instant.parse("2026-12-15T20:00:00Z"));
        assertTrue(r.engine.creditPlacementOnce(S, "w", 5, 5, 5).join());
    }

    @Test
    void defaultObjectivesMatchTheCatalogThresholds() throws Exception {
        Rig r = rig(ON);
        var o = r.engine.config().objectives();
        assertEquals(100, o.get("miner_ores").requirements().get(0).target());
        assertEquals(256, o.get("farmer_crops").requirements().get(0).target());
        assertEquals(30, o.get("archer_ranged").requirements().get(0).target());
        assertEquals(3, o.get("legendary_week").requirements().size());
        // every internal-source crate in the catalog is reachable by some recipe (or is documented meta/provider driven)
        java.util.Set<String> covered = new java.util.HashSet<>();
        o.values().forEach(d -> covered.add(d.crateId()));
        r.engine.config().progressions().forEach(p -> covered.add(p.crateId()));
        covered.add(r.engine.config().weekly().crateId());
        covered.add(r.engine.config().monthly().crateId());
        covered.add(r.engine.config().mystery().crateId());
        for (var d : r.kit.catalog.forRealm(RewardRealm.SURVIVAL)) {
            if (d.internalSource()) {
                assertTrue(covered.contains(d.id()), "no challenge recipe for internal crate " + d.id());
            }
        }
    }
}
