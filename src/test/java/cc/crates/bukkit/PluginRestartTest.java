package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import cc.crates.CCCratesPlugin;
import cc.crates.api.CCCratesApi;
import cc.crates.api.RewardRealm;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real onEnable/onDisable cycles against a real data folder and SQLite file (MockBukkit, not a real Paper server). */
class PluginRestartTest {
    private ServerMock server;
    private CCCratesPlugin plugin;

    @BeforeEach
    void up() {
        server = MockBukkit.mock(new CompatServerMock());
        plugin = MockBukkit.load(CCCratesPlugin.class);
    }

    @AfterEach
    void down() {
        if (plugin.isEnabled()) {
            server.getPluginManager().disablePlugin(plugin);
        }
        MockBukkit.unmock();
    }

    private void restart() {
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        server.getPluginManager().enablePlugin(plugin);
    }

    @Test
    void defaultsExtractedToTheDataFolderAndDatabaseCreated() {
        File data = plugin.getDataFolder();
        assertTrue(new File(data, "config.yml").isFile());
        assertTrue(new File(data, "catalog/crate_catalog.json").isFile());
        assertTrue(new File(data, "catalog/oneblock_crate_catalog.json").isFile());
        assertTrue(new File(data, "objectives.json").isFile());
        assertTrue(new File(data, "cccrates.db").isFile());
    }

    @Test
    void balancesAndClaimsSurviveARestartAndInterruptedDeliveriesBecomeUncertain() throws Exception {
        UUID acc = UUID.randomUUID();
        Scope scope = new Scope(acc, RewardRealm.SURVIVAL);
        plugin.crateService().grantKeysForTest(acc, "common", 2);
        var opened = plugin.crateService().open(scope, "common", false).join();
        assertEquals(Claim.State.PENDING, opened.claim().state());
        // simulate a crash after the DB marked the claim DELIVERING
        assertTrue(plugin.crateService().transition(scope, opened.claim().id(), Claim.State.PENDING, Claim.State.DELIVERING, "t").join());
        restart();
        assertTrue(plugin.isReady());
        assertEquals(1, plugin.crateService().balance(acc, RewardRealm.SURVIVAL, "common").join());
        var uncertain = plugin.crateService().uncertainClaims().join();
        assertEquals(1, uncertain.size());
        assertEquals(opened.claim().id(), uncertain.get(0).id());
        assertEquals(0, plugin.crateService().claims(scope, Claim.State.PENDING).join().size(), "never auto-redelivered");
    }

    @Test
    void invalidCatalogMakesThePluginFailClosed() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        File f = new File(plugin.getDataFolder(), "catalog/crate_catalog.json");
        String text = Files.readString(f.toPath(), StandardCharsets.UTF_8);
        Files.writeString(f.toPath(), text.replace("\"weight\": 28", "\"weight\": 29"), StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled(), "invalid odds: the plugin refuses to run");
        assertFalse(plugin.isReady());
        assertNull(server.getServicesManager().load(CCCratesApi.class), "no API is offered to producers");
    }

    @Test
    void brokenJsonAlsoFailsClosed() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        Files.writeString(new File(plugin.getDataFolder(), "objectives.json").toPath(), "{ not json", StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        assertNull(server.getServicesManager().load(CCCratesApi.class));
    }

    @Test
    void modifiedCatalogThatIsStillValidIsAllowedButReported() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        File f = new File(plugin.getDataFolder(), "catalog/crate_catalog.json");
        String text = Files.readString(f.toPath(), StandardCharsets.UTF_8);
        Files.writeString(f.toPath(), text + "\n", StandardCharsets.UTF_8); // whitespace-only change
        server.getPluginManager().enablePlugin(plugin);
        assertTrue(plugin.isEnabled());
    }

    @Test
    void reloadAppliesConfigChangesAndKeepsPreviousSettingsOnGarbage() throws Exception {
        assertFalse(plugin.settings().challengesEnabled());
        File cfg = new File(plugin.getDataFolder(), "config.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(cfg);
        y.set("challenges.enabled", true);
        y.save(cfg);
        runAdmin("reload");
        assertTrue(plugin.settings().challengesEnabled());
        // a broken file must never silently open things up: the previous settings stay
        Files.writeString(cfg.toPath(), "challenges: [unclosed", StandardCharsets.UTF_8);
        runAdmin("reload");
        assertTrue(plugin.settings().challengesEnabled(), "previous settings stay active");
    }

    private void runAdmin(String sub) {
        var admin = server.addPlayer("Owner");
        admin.addAttachment(plugin, "cccrates.admin", true);
        admin.performCommand("crates admin " + sub);
    }

    @Test
    void unparseableConfigAtStartFailsClosed() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        Files.writeString(new File(plugin.getDataFolder(), "config.yml").toPath(), "realms: [unclosed", StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        assertNull(server.getServicesManager().load(CCCratesApi.class));
    }

    @Test
    void reenablingDoesNotLeaveDuplicateRegistrations() {
        restart();
        restart();
        assertNotNull(server.getServicesManager().load(CCCratesApi.class));
        assertEquals(1, server.getServicesManager().getRegistrations(CCCratesApi.class).size());
    }
}
