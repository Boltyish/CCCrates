package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.entity.ZombieMock;
import cc.crates.Kit;
import cc.crates.api.RewardRealm;
import cc.crates.challenge.ActivityListener;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.realm.RealmGate.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Mob kills: natural kills count; spawner/egg/split mobs, non-player kills and abuse volumes do not. */
class MobKillTest {
    /** ZombieMock does not implement getKiller(); this models "last damaged by a player". */
    static final class KilledZombie extends ZombieMock {
        private final Player killer;

        KilledZombie(org.mockbukkit.mockbukkit.ServerMock server, Player killer, Location at) {
            super(server, UUID.randomUUID());
            this.killer = killer;
            setLocation(at);
        }

        @Override
        public Player getKiller() {
            return killer;
        }

        @Override
        public org.bukkit.event.entity.EntityDamageEvent getLastDamageCause() {
            return null;
        }
    }

    private BukkitKit k;
    private ActivityListener listener;
    private final AtomicLong tick = new AtomicLong(1);

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit(y -> {
            y.set("challenges.enabled", true);
            Kit.enableSource("hunter", "warrior", "nightmare").accept(y);
        });
        listener = new ActivityListener(k.plugin, k.realms, k.engine, () -> k.kit.settings, () -> k.lifesteal,
                () -> k.kit.clock.millis(), tick::get, (id, m) -> { });
        k.server.getPluginManager().registerEvents(listener, k.plugin);
    }

    @AfterEach
    void down() {
        k.close();
    }

    private int progress(PlayerMock p, String objective) {
        ChallengeEngine.Snapshot s = k.engine.snapshot(new Scope(p.getUniqueId(), RewardRealm.SURVIVAL)).join();
        return s.objectives().stream().filter(v -> v.def().id().equals(objective)).findFirst().orElseThrow().progress()[0][0];
    }

    private KilledZombie kill(PlayerMock killer, CreatureSpawnEvent.SpawnReason reason) {
        KilledZombie z = new KilledZombie(k.server, killer, new Location(k.survival, 30, 70, 30));
        k.server.getPluginManager().callEvent(new CreatureSpawnEvent(z, reason));
        k.server.getPluginManager().callEvent(new EntityDeathEvent(z, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.PLAYER_ATTACK).build(), new ArrayList<ItemStack>()));
        return z;
    }

    @Test
    void naturalKillsCountAndSwordKillsAlsoFeedTheSwordObjective() {
        PlayerMock p = k.player("Alex", k.survival);
        p.getInventory().setItemInMainHand(new ItemStack(Material.IRON_SWORD));
        for (int i = 0; i < 3; i++) {
            kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        }
        assertEquals(3, progress(p, "hunter_mobs"));
        assertEquals(3, progress(p, "warrior_sword"));
    }

    @Test
    void spawnerEggSlimeSplitAndCommandMobsAreIneligible() {
        PlayerMock p = k.player("Alex", k.survival);
        for (CreatureSpawnEvent.SpawnReason r : List.of(CreatureSpawnEvent.SpawnReason.SPAWNER, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG,
                CreatureSpawnEvent.SpawnReason.SLIME_SPLIT, CreatureSpawnEvent.SpawnReason.CUSTOM, CreatureSpawnEvent.SpawnReason.COMMAND,
                CreatureSpawnEvent.SpawnReason.DISPENSE_EGG, CreatureSpawnEvent.SpawnReason.BUILD_IRONGOLEM)) {
            kill(p, r);
        }
        assertEquals(0, progress(p, "hunter_mobs"));
        kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        assertEquals(1, progress(p, "hunter_mobs"));
    }

    @Test
    void killsWithoutAPlayerKillerDoNotCount() {
        PlayerMock p = k.player("Alex", k.survival);
        kill(null, CreatureSpawnEvent.SpawnReason.NATURAL);
        assertEquals(0, progress(p, "hunter_mobs"));
    }

    @Test
    void ineligibleStatesNeverCount() {
        PlayerMock creative = k.player("Creative", k.survival);
        creative.setGameMode(GameMode.CREATIVE);
        kill(creative, CreatureSpawnEvent.SpawnReason.NATURAL);
        PlayerMock anon = k.player("Anon", k.survival);
        k.authenticated.remove("Anon");
        kill(anon, CreatureSpawnEvent.SpawnReason.NATURAL);
        PlayerMock lobby = k.player("Lobby", k.lobby);
        kill(lobby, CreatureSpawnEvent.SpawnReason.NATURAL);
        for (PlayerMock p : List.of(creative, anon, lobby)) {
            assertEquals(0, progress(p, "hunter_mobs"), p.getName());
        }
    }

    @Test
    void killRateIsLimitedPerMinute() {
        PlayerMock p = k.player("Alex", k.survival);
        for (int i = 0; i < 45; i++) {
            kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        }
        assertEquals(30, progress(p, "hunter_mobs"), "mob-kills-per-minute = 30");
        k.kit.clock.advanceSeconds(61);
        for (int i = 0; i < 5; i++) {
            kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        }
        assertEquals(35, progress(p, "hunter_mobs"));
    }

    @Test
    void nightOverworldKillsFeedTheNightmareObjectiveOnly() {
        PlayerMock p = k.player("Alex", k.survival);
        k.survival.setTime(6000);
        kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        assertEquals(0, progress(p, "nightmare_night"));
        k.survival.setTime(15000);
        kill(p, CreatureSpawnEvent.SpawnReason.NATURAL);
        assertEquals(1, progress(p, "nightmare_night"));
    }
}
