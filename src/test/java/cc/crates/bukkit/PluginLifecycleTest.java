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
import cc.crates.api.ProducerRegistration;
import cc.crates.api.RewardRealm;
import cc.crates.api.spi.ChangelogProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real plugin.yml + real onEnable under MockBukkit (NOT a real Paper server). */
class PluginLifecycleTest {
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

    @Test
    void enablesFailClosedWithServiceAndCommands() {
        assertTrue(plugin.isEnabled());
        assertTrue(plugin.isReady());
        assertEquals(43, plugin.crateService().catalog().all().size());
        assertNotNull(plugin.getCommand("crates"));
        assertNotNull(plugin.getCommand("challenges"));
        CCCratesApi api = server.getServicesManager().load(CCCratesApi.class);
        assertNotNull(api);
        // nothing is verified, so no realm is active and nothing is configured
        assertFalse(api.isRealmActive(RewardRealm.SURVIVAL));
        assertFalse(api.isRealmActive(RewardRealm.ONEBLOCK));
        assertEquals(ProducerRegistration.Status.NOT_CONFIGURED,
                api.registerProducer(MockBukkit.createMockPlugin("Stranger"), 1, () -> true).status());
        assertEquals(ProducerRegistration.Status.DISABLED,
                api.registerProducer(MockBukkit.createMockPlugin("CCRewards"), 1, () -> true).status());
        assertEquals(ProducerRegistration.Status.DISABLED,
                api.registerProducer(MockBukkit.createMockPlugin("CCChristmas"), 1, () -> true).status());
        assertEquals(ProducerRegistration.Status.DISABLED,
                api.registerProducer(MockBukkit.createMockPlugin("CCOneBlock"), 1, () -> true).status());
    }

    @Test
    void shippedDefaultsAreAllLockedOrDisabled() {
        var s = plugin.settings();
        assertFalse(s.challengesEnabled());
        assertFalse(s.realm(RewardRealm.ONEBLOCK).enabled());
        assertTrue(s.events().values().stream().noneMatch(e -> e.enabled()));
        assertTrue(s.producers().values().stream().noneMatch(p -> p.enabled()));
        plugin.crateService().catalog().all().values().forEach(d -> {
            assertFalse(plugin.crateService().keySourceEnabled(d), "key source must be off by default: " + d.id());
            if (d.seasonal() || d.realm() == RewardRealm.ONEBLOCK) {
                assertFalse(plugin.crateService().crateEnabled(d), "must be disabled by default: " + d.id());
            }
        });
    }

    @Test
    void changelogProviderPublishesOnlyShippedFeatures() {
        ChangelogProvider c = server.getServicesManager().load(ChangelogProvider.class);
        assertNotNull(c);
        assertEquals("CCCrates", c.pluginName());
        assertEquals("1.0.3-mc1.21.11", c.version());
        c.playerNotes().forEach(n -> assertFalse(n.toLowerCase().contains("oneblock island"), n));
    }

    @Test
    void disableUnregistersEverything() {
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        assertNull(server.getServicesManager().load(CCCratesApi.class));
        assertNull(server.getServicesManager().load(ChangelogProvider.class));
    }
}
