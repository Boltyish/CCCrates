package cc.crates.bukkit;

import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.Kit;
import cc.crates.api.RewardRealm;
import cc.crates.api.spi.LifestealParticipation;
import cc.crates.api.spi.OneBlockAdapter;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.challenge.ObjectivesConfig;
import cc.crates.gui.ChallengeController;
import cc.crates.gui.GuiListener;
import cc.crates.service.CrateService;
import cc.crates.service.DeliveryService;
import cc.crates.service.ProducerManager;
import cc.crates.service.Settings;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

/**
 * MockBukkit fixture with real components and TEST adapters for auth and MyWorlds groups.
 * The clock is the Kit's controllable clock; the TransitionTracker uses it too so "settled" is deterministic.
 */
public final class BukkitKit implements AutoCloseable {
    public final ServerMock server = MockBukkit.mock(new CompatServerMock());
    public final Plugin plugin = MockBukkit.createMockPlugin();
    public final Set<String> authenticated = new HashSet<>();
    public final Map<String, String> groups = new HashMap<>();
    public final CompatWorldMock survival;
    public final CompatWorldMock nether;
    public final CompatWorldMock lobby;
    public final CompatWorldMock oneblockWorld;
    public final Kit kit;
    public final TransitionTracker transitions;
    public final RealmService realms;
    public final ProducerManager producers;
    public final DeliveryService delivery;
    public final CrateController controller;
    public final ChallengeEngine engine;
    public final ChallengeController challengeGui;
    public volatile OneBlockAdapter oneblock;
    public volatile LifestealParticipation lifesteal;

    public BukkitKit() throws Exception {
        this(c -> { });
    }

    public BukkitKit(Consumer<YamlConfiguration> tweak) throws Exception {
        survival = new CompatWorldMock();
        survival.setName("world");
        nether = new CompatWorldMock();
        nether.setName("world_nether");
        lobby = new CompatWorldMock();
        lobby.setName("lobby");
        oneblockWorld = new CompatWorldMock();
        oneblockWorld.setName("oneblock_world");
        for (WorldMock w : List.of(survival, nether, lobby, oneblockWorld)) {
            server.addWorld(w);
        }
        groups.put("world", "world");
        groups.put("world_nether", "world");
        groups.put("lobby", "lobbygroup");
        groups.put("oneblock_world", "oneblock");

        Consumer<YamlConfiguration> base = y -> {
            y.set("realms.survival.enabled", true);
            y.set("realms.survival.inventory-group", "world");
            y.set("realms.survival.worlds", List.of(
                    Map.of("name", "world", "uuid", survival.getUID().toString()),
                    Map.of("name", "world_nether", "uuid", nether.getUID().toString())));
            y.set("transition.settle-ticks", 20);
        };
        kit = new Kit(base.andThen(tweak));
        transitions = new TransitionTracker(() -> kit.clock.millis(), () -> kit.settings.settleTicks());
        realms = new RealmService(() -> kit.settings, new AuthAdapter() {
            @Override
            public boolean isAuthenticated(org.bukkit.entity.Player p) {
                return authenticated.contains(p.getName());
            }

            @Override
            public String describe() {
                return "test";
            }
        }, new GroupAdapter() {
            @Override
            public Optional<String> groupOf(String world) {
                return Optional.ofNullable(groups.get(world));
            }

            @Override
            public String describe() {
                return "test";
            }
        }, transitions, java.util.logging.Logger.getLogger("test"));
        server.getPluginManager().registerEvents(transitions, plugin);
        realms.rebuild();
        producers = new ProducerManager(kit.service, () -> kit.settings, realms::gate, kit.clock);
        delivery = new DeliveryService(kit.service, new BukkitDeliveryPort(realms), Runnable::run, null);
        controller = new CrateController(plugin, realms, kit.service, delivery, () -> kit.settings, () -> oneblock);
        ObjectivesConfig cfg = ObjectivesConfig.load(new java.io.InputStreamReader(
                BukkitKit.class.getResourceAsStream("/objectives.json"), java.nio.charset.StandardCharsets.UTF_8),
                id -> kit.catalog.get(id) != null);
        engine = new ChallengeEngine(kit.db, cfg, kit.service, producers, () -> kit.settings, kit.clock, name -> {
            LifestealParticipation l = lifesteal;
            return "lifesteal".equals(name) && l != null && l.isHealthy();
        });
        challengeGui = new ChallengeController(controller, () -> engine);
        server.getPluginManager().registerEvents(new GuiListener(controller, challengeGui), plugin);
    }

    /** Run queued main-thread tasks and the given number of ticks. */
    public void tick(int n) {
        server.getScheduler().performTicks(n);
    }

    public CrateService service() {
        return kit.service;
    }

    public Settings settings() {
        return kit.settings;
    }

    public void reconfigure(Consumer<YamlConfiguration> tweak) {
        Consumer<YamlConfiguration> prior = y -> { };
        kit.reconfigure(y -> {
            y.set("realms.survival.enabled", true);
            y.set("realms.survival.inventory-group", "world");
            y.set("realms.survival.worlds", List.of(
                    Map.of("name", "world", "uuid", survival.getUID().toString()),
                    Map.of("name", "world_nether", "uuid", nether.getUID().toString())));
            tweak.accept(y);
        });
        realms.rebuild();
    }

    /** Join, authenticate and let the transition settle in the given world. */
    public PlayerMock player(String name, WorldMock world) {
        authenticated.add(name);
        PlayerMock p = new OnlinePlayerMock(server, name);
        server.addPlayer(p);
        p.teleport(world.getSpawnLocation());
        transitions.begin(p);
        kit.clock.advanceSeconds(5);
        return p;
    }

    /** MockBukkit 1.5.2 reports isOnline()==false for added players; a real connected player is online. */
    public static final class OnlinePlayerMock extends PlayerMock {
        public OnlinePlayerMock(ServerMock server, String name) {
            super(server, name);
        }

        @Override
        public boolean isOnline() {
            return !disconnected;
        }

        private volatile boolean disconnected;

        public void markOffline() {
            disconnected = true;
        }
    }

    @Override
    public void close() {
        server.getScheduler().cancelTasks(plugin);
        MockBukkit.unmock();
    }
}
