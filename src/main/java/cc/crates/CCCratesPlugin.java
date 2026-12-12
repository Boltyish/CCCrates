package cc.crates;

import cc.crates.api.CCCratesApi;
import cc.crates.api.spi.ChangelogProvider;
import cc.crates.api.spi.LifestealParticipation;
import cc.crates.api.spi.OneBlockAdapter;
import cc.crates.bukkit.AuthAdapter;
import cc.crates.bukkit.BukkitDeliveryPort;
import cc.crates.bukkit.CrateBlockListener;
import cc.crates.bukkit.CrateController;
import cc.crates.bukkit.GroupAdapter;
import cc.crates.bukkit.Msg;
import cc.crates.bukkit.MyWorldsFileGroups;
import cc.crates.bukkit.NoAuth;
import cc.crates.bukkit.NoGroups;
import cc.crates.bukkit.OpenLoginAuth;
import cc.crates.bukkit.PlacementStore;
import cc.crates.bukkit.RealmService;
import cc.crates.bukkit.SessionListener;
import cc.crates.bukkit.TransitionTracker;
import cc.crates.catalog.CatalogLoader;
import cc.crates.catalog.CatalogLoader.Catalog;
import cc.crates.challenge.ActivityListener;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.challenge.ObjectivesConfig;
import cc.crates.command.ChallengesCommand;
import cc.crates.command.CratesCommand;
import cc.crates.db.Database;
import cc.crates.gui.ChallengeController;
import cc.crates.gui.GuiHolder;
import cc.crates.gui.GuiListener;
import cc.crates.service.CrateService;
import cc.crates.service.DeliveryService;
import cc.crates.service.ProducerManager;
import cc.crates.service.RandomSource;
import cc.crates.service.Settings;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * CCCrates 1.0.1. Fail-closed: invalid catalogs or an unusable database disable the plugin entirely (no rewards at all).
 * Everything that mints keys or touches inventories is off or locked until the owner verifies and enables it in config.yml.
 */
// Not final: MockBukkit 4 loads a plugin main class through a generated subclass.
public class CCCratesPlugin extends JavaPlugin {
    static final String CATALOG_SURVIVAL = "catalog/crate_catalog.json";
    static final String CATALOG_ONEBLOCK = "catalog/oneblock_crate_catalog.json";
    static final String OBJECTIVES = "objectives.json";

    private volatile Settings settings;
    private ExecutorService dbExecutor;
    private Database database;
    private CrateService service;
    private ProducerManager producers;
    private RealmService realms;
    private PlacementStore placements;
    private ChallengeEngine challenges;
    private ActivityListener activity;
    private CrateController controller;
    private boolean ready;

    /** Used by the real server loader. */
    public CCCratesPlugin() {
        super();
    }

    /** Test seam required by MockBukkit; never used by the real server. */
    protected CCCratesPlugin(org.bukkit.plugin.java.JavaPluginLoader loader, org.bukkit.plugin.PluginDescriptionFile description,
                             File dataFolder, File file) {
        super(loader, description, dataFolder, file);
    }

    // ---- accessors used by tests and tooling
    public ProducerManager producers() {
        return producers;
    }

    public CrateService crateService() {
        return service;
    }

    public RealmService realmService() {
        return realms;
    }

    public CrateController controller() {
        return controller;
    }

    public ChallengeEngine challengeEngine() {
        return challenges;
    }

    public PlacementStore placements() {
        return placements;
    }

    public ActivityListener activityListener() {
        return activity;
    }

    public Settings settings() {
        return settings;
    }

    public boolean isReady() {
        return ready;
    }

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            for (String r : new String[]{CATALOG_SURVIVAL, CATALOG_ONEBLOCK, OBJECTIVES}) {
                if (!new File(getDataFolder(), r).exists()) {
                    saveResource(r, false);
                }
            }
            YamlConfiguration cfg = readConfigStrict();
            settings = Settings.parse(cfg);
            settings.warnings().forEach(w -> getLogger().warning("[config] " + w));

            Catalog catalog = loadCatalog();
            ObjectivesConfig objectives = loadObjectives(catalog);
            warnIfModified(CATALOG_SURVIVAL);
            warnIfModified(CATALOG_ONEBLOCK);
            warnIfModified(OBJECTIVES);

            dbExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "CCCrates-DB");
                t.setDaemon(true);
                return t;
            });
            Path dbFile = new File(getDataFolder(), cfg.getString("database.file", "cccrates.db")).toPath();
            database = Database.open(dbFile, dbExecutor, getLogger());

            Clock clock = Clock.systemUTC();
            service = new CrateService(database, catalog, () -> settings, clock, RandomSource.secure());
            realms = new RealmService(() -> settings, buildAuth(settings), buildGroups(settings),
                    new TransitionTracker(System::currentTimeMillis, () -> settings.settleTicks()), getLogger());
            // TransitionTracker must be the one registered as listener: reuse the instance held by RealmService
            getServer().getPluginManager().registerEvents(realms.transitions(), this);
            realms.transitions().beginAll(Bukkit.getOnlinePlayers());
            realms.rebuild();
            getLogger().info("[auth] " + realms.auth().probe() + " | [groups] " + realms.groups().describe());

            producers = new ProducerManager(service, () -> settings, realms::gate, clock);
            getServer().getServicesManager().register(CCCratesApi.class, producers, this, ServicePriority.Normal);

            DeliveryService delivery = new DeliveryService(service, new BukkitDeliveryPort(realms),
                    r -> Bukkit.getScheduler().runTask(this, r), null);
            controller = new CrateController(this, realms, service, delivery, () -> settings, this::oneBlock);

            challenges = new ChallengeEngine(database, objectives, service, producers, () -> settings, clock, this::providerOk);
            activity = new ActivityListener(this, realms, challenges, () -> settings, this::lifesteal,
                    System::currentTimeMillis, () -> Bukkit.getCurrentTick(), this::notifyPlayer);
            getServer().getPluginManager().registerEvents(activity, this);
            Bukkit.getScheduler().runTaskTimer(this, activity::validatePlacements, 20L, 20L);

            ChallengeController challengeGui = new ChallengeController(controller, () -> challenges);
            getServer().getPluginManager().registerEvents(new GuiListener(controller, challengeGui), this);

            placements = new PlacementStore(database, System::currentTimeMillis);
            placements.load().whenComplete((n, e) -> {
                if (e != null) {
                    getLogger().severe("Could not load crate placements: " + e.getClass().getSimpleName());
                }
            });
            getServer().getPluginManager().registerEvents(new CrateBlockListener(placements, controller), this);
            SessionListener sessions = new SessionListener(this, realms, service, controller, () -> settings.settleTicks());
            getServer().getPluginManager().registerEvents(sessions, this);
            sessions.sweepOnline();

            CratesCommand crates = new CratesCommand(this, controller, producers, placements, () -> settings,
                    this::reloadConfigSafely, this::statusLines);
            getCommand("crates").setExecutor(crates);
            getCommand("crates").setTabCompleter(crates);
            getCommand("challenges").setExecutor(new ChallengesCommand(challengeGui));

            getServer().getServicesManager().register(ChangelogProvider.class, new Changelog(), this, ServicePriority.Normal);

            service.recoverOnStartup().whenComplete((n, e) -> {
                if (e != null) {
                    getLogger().severe("Startup recovery failed: " + e.getClass().getSimpleName());
                } else if (n != null && n > 0) {
                    getLogger().warning(n + " reward delivery(ies) were interrupted and are now UNCERTAIN. Review: /crates admin uncertain");
                }
            });
            ready = true;
            getLogger().info("CCCrates " + getDescription().getVersion() + " enabled: " + catalog.all().size()
                    + " crates, realms locked until verified. Run /crates admin status.");
        } catch (Exception | LinkageError e) {
            getLogger().severe("CCCrates failed closed and will not run: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            ready = false;
            shutdownResources();
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        ready = false;
        Bukkit.getScheduler().cancelTasks(this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            org.bukkit.inventory.InventoryView view = p.getOpenInventory();
            if (view != null && view.getTopInventory() != null && view.getTopInventory().getHolder() instanceof GuiHolder) {
                p.closeInventory();
            }
        }
        shutdownResources();
    }

    private void shutdownResources() {
        try {
            if (producers != null) {
                producers.shutdown();
            }
            getServer().getServicesManager().unregisterAll(this);
        } catch (RuntimeException ignored) {
            // shutting down anyway
        }
        if (dbExecutor != null) {
            dbExecutor.shutdown();
            try {
                dbExecutor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (database != null) {
            database.close();
        }
    }

    // ------------------------------------------------------------------------------------------ loading

    /** A config.yml that cannot be parsed must never silently turn into an empty config: fail (start) or keep (reload). */
    private YamlConfiguration readConfigStrict() throws IOException, InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.load(new File(getDataFolder(), "config.yml"));
        try (InputStream in = getResource("config.yml")) {
            if (in != null) {
                y.setDefaults(YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, StandardCharsets.UTF_8)));
            }
        }
        return y;
    }

    private Catalog loadCatalog() throws IOException {
        try (Reader s = Files.newBufferedReader(new File(getDataFolder(), CATALOG_SURVIVAL).toPath(), StandardCharsets.UTF_8);
             Reader o = Files.newBufferedReader(new File(getDataFolder(), CATALOG_ONEBLOCK).toPath(), StandardCharsets.UTF_8)) {
            return CatalogLoader.load(s, o);
        }
    }

    private ObjectivesConfig loadObjectives(Catalog catalog) throws IOException {
        try (Reader r = Files.newBufferedReader(new File(getDataFolder(), OBJECTIVES).toPath(), StandardCharsets.UTF_8)) {
            return ObjectivesConfig.load(r, id -> catalog.get(id) != null);
        }
    }

    /** The shipped catalogs are canonical (CCIS). A different data-folder copy is allowed but loudly reported. */
    private void warnIfModified(String resource) {
        try (InputStream in = getResource(resource)) {
            if (in == null) {
                return;
            }
            String shipped = sha256(in.readAllBytes());
            String local = sha256(Files.readAllBytes(new File(getDataFolder(), resource).toPath()));
            if (!shipped.equals(local)) {
                getLogger().warning("[catalog] " + resource + " differs from the version shipped in this jar. Canonical odds/caps are "
                        + "defined by the V4 catalog; confirm the change was approved.");
            }
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            getLogger().warning("[catalog] could not compare " + resource);
        }
    }

    private static String sha256(byte[] data) throws java.security.NoSuchAlgorithmException {
        StringBuilder sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private AuthAdapter buildAuth(Settings s) {
        return "OPENLOGIN".equalsIgnoreCase(s.authProvider()) ? new OpenLoginAuth(s.authPlugin(), getLogger()) : new NoAuth();
    }

    private GroupAdapter buildGroups(Settings s) {
        if (!"MYWORLDS_FILE".equalsIgnoreCase(s.groupProvider())) {
            return new NoGroups();
        }
        File f = new File(s.groupFile());
        if (!f.isAbsolute()) {
            File root = getDataFolder().getAbsoluteFile().getParentFile().getParentFile();
            f = new File(root, s.groupFile());
        }
        return new MyWorldsFileGroups(f);
    }

    // ------------------------------------------------------------------------------------------ optional providers

    /** Latest healthy OneBlock provider or null. Never throws; a disappearing provider simply locks OneBlock crates. */
    private OneBlockAdapter oneBlock() {
        try {
            return getServer().getServicesManager().load(OneBlockAdapter.class);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private LifestealParticipation lifesteal() {
        try {
            return getServer().getServicesManager().load(LifestealParticipation.class);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private boolean providerOk(String name) {
        if ("lifesteal".equalsIgnoreCase(name)) {
            LifestealParticipation l = lifesteal();
            try {
                return l != null && l.spiVersion() == LifestealParticipation.SPI_VERSION && l.isHealthy();
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        }
        return false;
    }

    private void notifyPlayer(java.util.UUID account, String message) {
        Runnable r = () -> {
            Player p = Bukkit.getPlayer(account);
            if (p != null) {
                Msg.send(p, message);
            }
        };
        if (Bukkit.isPrimaryThread()) {
            r.run();
        } else {
            Bukkit.getScheduler().runTask(this, r);
        }
    }

    // ------------------------------------------------------------------------------------------ admin helpers

    private List<String> reloadConfigSafely() {
        List<String> out = new ArrayList<>();
        try {
            Settings next = Settings.parse(readConfigStrict());
            settings = next;
            realms.rebuild();
            out.add("Config reloaded. Catalogs and objectives need a restart to change. Auth/inventory adapters need a restart to change.");
            next.warnings().forEach(w -> out.add("warning: " + w));
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            out.add("Reload failed (" + e.getClass().getSimpleName() + "); the previous settings stay active.");
        }
        return out;
    }

    private List<String> statusLines() {
        List<String> out = new ArrayList<>();
        out.add("CCCrates " + getDescription().getVersion() + " ready=" + ready);
        out.add("Catalog: " + service.catalog().all().size() + " crates; DB schema v" + Database.CURRENT_VERSION);
        out.addAll(realms.diagnostics());
        out.add("Auth: " + realms.auth().describe() + " | Groups: " + realms.groups().describe());
        out.add("Producers registered: " + producers.registeredProducers());
        out.add("Challenges enabled in config: " + settings.challengesEnabled());
        out.add("OneBlock adapter: " + (oneBlock() != null) + " | Lifesteal adapter: " + (lifesteal() != null));
        out.add("Seasonal event windows: " + settings.events().keySet());
        return out;
    }

    /** Player-facing notes for CCUpdates: only features that actually ship in this build. */
    private final class Changelog implements ChangelogProvider {
        @Override
        public String pluginName() {
            return "CCCrates";
        }

        @Override
        public String version() {
            return getDescription().getVersion();
        }

        @Override
        public List<String> playerNotes() {
            return List.of("Virtual-key crates with full odds previews (/crates).",
                    "Weekly challenges tracked automatically (/challenges).",
                    "Survival and OneBlock rewards are kept separate.",
                    "Fixed: logged-in players in the Survival worlds are now recognised, and a locked crate menu tells you why.");
        }
    }
}
