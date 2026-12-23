package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.Kit;
import cc.crates.api.RewardRealm;
import cc.crates.challenge.ActivityListener;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.realm.RealmGate.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real listener + real engine + real SQLite; only auth/groups/clock are test doubles. */
class ActivityListenerTest {
    private BukkitKit k;
    private ActivityListener listener;
    private final AtomicLong tick = new AtomicLong(1000);
    private final List<String> notifications = new ArrayList<>();

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit(y -> {
            y.set("challenges.enabled", true);
            Kit.enableSource("miner", "builder", "explorer", "common").accept(y);
        });
        listener = new ActivityListener(k.plugin, k.realms, k.engine, () -> k.kit.settings, () -> k.lifesteal,
                () -> k.kit.clock.millis(), tick::get, (id, m) -> notifications.add(m));
        k.server.getPluginManager().registerEvents(listener, k.plugin);
    }

    @AfterEach
    void down() {
        k.close();
    }

    private Scope scope(PlayerMock p) {
        return new Scope(p.getUniqueId(), RewardRealm.SURVIVAL);
    }

    private int progress(PlayerMock p, String objective) {
        ChallengeEngine.Snapshot s = k.engine.snapshot(scope(p)).join();
        for (ChallengeEngine.ObjectiveView v : s.objectives()) {
            if (v.def().id().equals(objective)) {
                return v.progress()[0][0];
            }
        }
        throw new IllegalStateException(objective);
    }

    private BlockBreakEvent mine(PlayerMock p, int x, Material m) {
        Block b = k.survival.getBlockAt(x, 40, 0);
        b.setType(m);
        BlockBreakEvent e = new BlockBreakEvent(b, p);
        k.server.getPluginManager().callEvent(e);
        tick.incrementAndGet();
        return e;
    }

    @Test
    void verifiedSurvivalMiningCreditsAndPersistsProgress() {
        PlayerMock p = k.player("Alex", k.survival);
        for (int i = 0; i < 7; i++) {
            mine(p, i, Material.DIAMOND_ORE);
        }
        assertEquals(7, progress(p, "miner_ores"));
        mine(p, 20, Material.STONE);
        mine(p, 21, Material.DIRT);
        assertEquals(7, progress(p, "miner_ores"), "non-ore blocks do not count");
    }

    @Test
    void trackingIsOffUnlessTheOwnerEnabledChallenges() {
        k.reconfigure(y -> y.set("challenges.enabled", false));
        PlayerMock p = k.player("Alex", k.survival);
        mine(p, 0, Material.DIAMOND_ORE);
        assertEquals(0, progress(p, "miner_ores"));
    }

    @Test
    void unauthenticatedCreativeLobbyAndUnsettledPlayersNeverCount() {
        PlayerMock anon = k.player("Anon", k.survival);
        k.authenticated.remove("Anon");
        mine(anon, 0, Material.DIAMOND_ORE);

        PlayerMock creative = k.player("Creative", k.survival);
        creative.setGameMode(GameMode.CREATIVE);
        mine(creative, 1, Material.DIAMOND_ORE);

        PlayerMock spectator = k.player("Spec", k.survival);
        spectator.setGameMode(GameMode.SPECTATOR);
        mine(spectator, 2, Material.DIAMOND_ORE);

        PlayerMock lobby = k.player("Lobby", k.lobby);
        mine(lobby, 3, Material.DIAMOND_ORE);

        PlayerMock fresh = k.player("Fresh", k.survival);
        k.transitions.begin(fresh); // just changed world: inventory swap not settled
        mine(fresh, 4, Material.DIAMOND_ORE);

        for (PlayerMock p : List.of(anon, creative, spectator, lobby, fresh)) {
            assertEquals(0, progress(p, "miner_ores"), p.getName());
        }
    }

    @Test
    void cancelledBreaksDoNotCount() {
        PlayerMock p = k.player("Alex", k.survival);
        Block b = k.survival.getBlockAt(0, 40, 0);
        b.setType(Material.DIAMOND_ORE);
        // a protection plugin cancels at a lower priority than MONITOR
        k.server.getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOW)
            public void onBreak(BlockBreakEvent e) {
                e.setCancelled(true);
            }
        }, k.plugin);
        BlockBreakEvent e = new BlockBreakEvent(b, p);
        k.server.getPluginManager().callEvent(e);
        assertTrue(e.isCancelled());
        assertEquals(0, progress(p, "miner_ores"));
    }

    @Test
    void placedOreLoopsDoNotCount() {
        PlayerMock p = k.player("Alex", k.survival);
        for (int i = 0; i < 5; i++) {
            Block b = k.survival.getBlockAt(i, 41, 0);
            b.setType(Material.DIAMOND_ORE);
            k.server.getPluginManager().callEvent(new BlockPlaceEvent(b, b.getState(), b.getRelative(0, -1, 0),
                    new ItemStack(Material.DIAMOND_ORE), p, true, EquipmentSlot.HAND));
            tick.incrementAndGet();
            k.server.getPluginManager().callEvent(new BlockBreakEvent(b, p));
            tick.incrementAndGet();
        }
        assertEquals(0, progress(p, "miner_ores"), "place + break loop credits nothing");
        // the mark is consumed: a natural block at the same spot counts normally afterwards
        mine(p, 0, Material.DIAMOND_ORE);
        assertEquals(1, progress(p, "miner_ores"));
    }

    @Test
    void syntheticMultiBreakCreditsOnlyTheInitiatingBlockPerTick() {
        PlayerMock p = k.player("Alex", k.survival);
        long t = tick.get();
        for (int i = 0; i < 20; i++) { // VeinMiner-style: 20 events in one tick
            Block b = k.survival.getBlockAt(i, 42, 0);
            b.setType(Material.DIAMOND_ORE);
            k.server.getPluginManager().callEvent(new BlockBreakEvent(b, p));
            assertEquals(t, tick.get());
        }
        assertEquals(1, progress(p, "miner_ores"));
    }

    @Test
    void blockPlacingIsOnlyCreditedAfterTheValidationWindowAndOncePerLocation() {
        PlayerMock p = k.player("Alex", k.survival);
        Block b = k.survival.getBlockAt(5, 50, 5);
        b.setType(Material.COBBLESTONE);
        k.server.getPluginManager().callEvent(new BlockPlaceEvent(b, b.getState(), b.getRelative(0, -1, 0),
                new ItemStack(Material.COBBLESTONE), p, true, EquipmentSlot.HAND));
        assertEquals(1, listener.pendingPlacementCount());
        listener.validatePlacements();
        assertEquals(0, progress(p, "builder_blocks"), "too early");
        k.kit.clock.advanceSeconds(301);
        listener.validatePlacements();
        assertEquals(1, progress(p, "builder_blocks"));
        // place-break-place at the very same spot in the same week credits only once
        k.server.getPluginManager().callEvent(new BlockPlaceEvent(b, b.getState(), b.getRelative(0, -1, 0),
                new ItemStack(Material.COBBLESTONE), p, true, EquipmentSlot.HAND));
        k.kit.clock.advanceSeconds(301);
        listener.validatePlacements();
        assertEquals(1, progress(p, "builder_blocks"));
    }

    @Test
    void blocksBrokenBeforeValidationAreNeverCredited() {
        PlayerMock p = k.player("Alex", k.survival);
        Block b = k.survival.getBlockAt(6, 50, 6);
        b.setType(Material.COBBLESTONE);
        k.server.getPluginManager().callEvent(new BlockPlaceEvent(b, b.getState(), b.getRelative(0, -1, 0),
                new ItemStack(Material.COBBLESTONE), p, true, EquipmentSlot.HAND));
        k.server.getPluginManager().callEvent(new BlockBreakEvent(b, p));
        assertEquals(0, listener.pendingPlacementCount());
        k.kit.clock.advanceSeconds(400);
        listener.validatePlacements();
        assertEquals(0, progress(p, "builder_blocks"));
    }

    @Test
    void explorationCreditsEachAreaOnceEverAndNeverNearSpawn() {
        PlayerMock p = k.player("Alex", k.survival);
        Location far1 = new Location(k.survival, 5000, 70, 5000);
        Location far2 = new Location(k.survival, 5100, 70, 5000); // another 4x4-chunk cell
        step(p, new Location(k.survival, 10, 70, 10), far1);
        k.kit.clock.advanceSeconds(10);
        assertEquals(1, progress(p, "explorer_areas"));
        step(p, far1, far1.clone().add(3, 0, 3)); // same area
        assertEquals(1, progress(p, "explorer_areas"));
        step(p, far1, far2);
        assertEquals(2, progress(p, "explorer_areas"));
        step(p, far2, far1);
        step(p, far1, far2);
        assertEquals(2, progress(p, "explorer_areas"), "revisiting never re-credits");
        // near world spawn nothing counts
        Location near = k.survival.getSpawnLocation().clone().add(20, 0, 20);
        step(p, far1, near);
        assertEquals(2, progress(p, "explorer_areas"));
    }

    @Test
    void snowyAreasAlsoFeedTheSnowMetric() {
        PlayerMock p = k.player("Alex", k.survival);
        k.survival.biome = org.bukkit.block.Biome.SNOWY_PLAINS; // SNOWY_TUNDRA was renamed in 1.18
        Location far = new Location(k.survival, 6000, 70, 6000);
        k.kit.clock.advanceSeconds(10);
        step(p, new Location(k.survival, 10, 70, 10), far);
        assertEquals(1, progress(p, "explorer_areas"));
        assertEquals(1, progress(p, "frostbite_snow"), "first requirement of Frostbite is snowy areas");
        k.survival.biome = org.bukkit.block.Biome.PLAINS;
        step(p, far, new Location(k.survival, 7000, 70, 7000));
        assertEquals(2, progress(p, "explorer_areas"));
        assertEquals(1, progress(p, "frostbite_snow"), "plains area does not feed the snowy metric");
    }

    @Test
    void groveAndJaggedPeaksCountAsSnowy() { // owner decision D-8
        PlayerMock p = k.player("Alex", k.survival);
        k.kit.clock.advanceSeconds(10);
        k.survival.biome = org.bukkit.block.Biome.GROVE;
        Location a = new Location(k.survival, 6000, 70, 6000);
        step(p, new Location(k.survival, 10, 70, 10), a);
        assertEquals(1, progress(p, "frostbite_snow"), "GROVE feeds the snowy metric");
        k.survival.biome = org.bukkit.block.Biome.JAGGED_PEAKS;
        Location b = new Location(k.survival, 7000, 70, 7000);
        step(p, a, b);
        assertEquals(2, progress(p, "frostbite_snow"), "JAGGED_PEAKS feeds the snowy metric");
        k.survival.biome = org.bukkit.block.Biome.STONY_PEAKS;
        step(p, b, new Location(k.survival, 8000, 70, 8000));
        assertEquals(2, progress(p, "frostbite_snow"), "STONY_PEAKS has no snow cover and does not count");
    }

    @Test
    void placementsInUnloadedChunksAreNotCredited() {
        PlayerMock p = k.player("Alex", k.survival);
        Block b = k.survival.getBlockAt(70, 50, 70);
        b.setType(Material.COBBLESTONE);
        k.server.getPluginManager().callEvent(new BlockPlaceEvent(b, b.getState(), b.getRelative(0, -1, 0),
                new ItemStack(Material.COBBLESTONE), p, true, EquipmentSlot.HAND));
        k.survival.markChunkUnloaded(70 >> 4, 70 >> 4);
        k.kit.clock.advanceSeconds(400);
        listener.validatePlacements();
        assertEquals(0, progress(p, "builder_blocks"));
    }

    @Test
    void teleportsAreNotExploration() {
        PlayerMock p = k.player("Alex", k.survival);
        Location far = new Location(k.survival, 8000, 70, 8000);
        p.teleport(far);
        k.kit.clock.advanceSeconds(1);
        step(p, far, far.clone().add(100, 0, 0));
        assertEquals(0, progress(p, "explorer_areas"), "grace period after a teleport");
    }

    private void step(PlayerMock p, Location from, Location to) {
        p.setLocation(to);
        k.server.getPluginManager().callEvent(new PlayerMoveEvent(p, from, to));
        k.tick(1);
    }

    @Test
    void completionNotifiesThePlayerExactlyOnce() {
        PlayerMock p = k.player("Alex", k.survival);
        for (int i = 0; i < 105; i++) {
            mine(p, i, Material.IRON_ORE);
        }
        long msgs = notifications.stream().filter(m -> m.contains("Challenge complete")).count();
        assertEquals(1, msgs);
        assertFalse(notifications.isEmpty());
    }
}
