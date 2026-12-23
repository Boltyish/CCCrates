package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import cc.crates.api.spi.OneBlockAdapter;
import cc.crates.gui.GuiHolder;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** OneBlock stays locked unless the realm AND the (mock) OneBlock provider prove everything. */
class OneBlockGateTest {
    private BukkitKit k;
    private final AtomicReference<String> phase = new AtomicReference<>("PHASE_ONE");
    private volatile boolean healthy = true;
    private volatile int spi = OneBlockAdapter.SPI_VERSION;

    private final OneBlockAdapter mock = new OneBlockAdapter() {
        @Override
        public int spiVersion() {
            return spi;
        }

        @Override
        public boolean isHealthy() {
            return healthy;
        }

        @Override
        public Optional<String> verifiedIslandPhase(UUID account) {
            return Optional.ofNullable(phase.get());
        }
    };

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
        k.reconfigure(y -> {
            y.set("realms.oneblock.enabled", true);
            y.set("realms.oneblock.isolation-verified", true);
            y.set("realms.oneblock.inventory-group", "oneblock");
            y.set("realms.oneblock.worlds", List.of(Map.of("name", "oneblock_world", "uuid", k.oneblockWorld.getUID().toString())));
            y.set("crates.oneblock:starter.enabled", true);
            y.set("crates.oneblock:miner.enabled", true);
            y.set("oneblock.phases.basic", "PHASE_ONE");
            y.set("oneblock.phases.farming", "PHASE_TWO");
            y.set("oneblock.phases.mining", "PHASE_THREE");
        });
    }

    @AfterEach
    void down() {
        k.close();
    }

    private Scope scope(PlayerMock p) {
        return new Scope(p.getUniqueId(), RewardRealm.ONEBLOCK);
    }

    private void grant(PlayerMock p, String crate) {
        k.service().grantKeysForTest(p.getUniqueId(), crate, 1);
    }

    private int items(PlayerMock p) {
        int n = 0;
        for (ItemStack s : p.getInventory().getContents()) {
            if (s != null && s.getType() != Material.AIR) {
                n += s.getAmount();
            }
        }
        return n;
    }

    @Test
    void withoutAProviderTheCrateStaysLockedAndTheKeyIsKept() {
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        assertTrue(k.realms.scopeOf(p).isPresent(), "realm itself is verified");
        grant(p, "oneblock:starter");
        k.controller.open(p, "oneblock:starter");
        k.tick(60);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "oneblock:starter").join());
        assertEquals(0, items(p));
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
    }

    @Test
    void healthyProviderWithMappedPhaseOpensAndDelivers() {
        k.oneblock = mock;
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        grant(p, "oneblock:starter");
        k.controller.open(p, "oneblock:starter");
        k.tick(80);
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "oneblock:starter").join());
        assertTrue(items(p) > 0);
        assertEquals(1, k.service().claims(scope(p), Claim.State.DELIVERED).join().size());
    }

    @Test
    void islandBelowTheCrateThemeIsLockedAsAWholeNoPartialUnlock() {
        k.oneblock = mock;
        phase.set("PHASE_ONE");
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        grant(p, "oneblock:miner");
        Optional<String> lock = k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:miner"));
        assertTrue(lock.isPresent());
        k.controller.open(p, "oneblock:miner");
        k.tick(60);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "oneblock:miner").join());
        phase.set("PHASE_THREE");
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:miner")).isEmpty());
    }

    @Test
    void unmappedOrUnknownPhaseAndUnverifiedIslandLockTheCrate() {
        k.oneblock = mock;
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        phase.set("SOME_UNMAPPED_PHASE");
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
        phase.set(null);
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
    }

    @Test
    void unhealthyOrIncompatibleProviderLocks() {
        k.oneblock = mock;
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isEmpty());
        healthy = false;
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
        healthy = true;
        spi = 99;
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
    }

    @Test
    void providerThatThrowsFailsClosed() {
        k.oneblock = new OneBlockAdapter() {
            @Override
            public int spiVersion() {
                return SPI_VERSION;
            }

            @Override
            public boolean isHealthy() {
                throw new IllegalStateException("boom");
            }

            @Override
            public Optional<String> verifiedIslandPhase(UUID account) {
                throw new IllegalStateException("boom");
            }
        };
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        assertTrue(k.controller.lockReason(scope(p), k.kit.catalog.get("oneblock:starter")).isPresent());
    }

    @Test
    void providerDisappearingWhileTheGuiIsOpenBlocksTheClick() {
        k.oneblock = mock;
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        grant(p, "oneblock:starter");
        k.controller.openPreview(p, "oneblock:starter");
        k.tick(2);
        GuiHolder h = (GuiHolder) p.getOpenInventory().getTopInventory().getHolder();
        int open = -1;
        for (int i = 0; i < 45; i++) {
            if ("open:oneblock:starter".equals(h.actionAt(i))) {
                open = i;
            }
        }
        assertTrue(open >= 0);
        k.oneblock = null; // CCOneBlock unloaded
        InventoryView view = p.getOpenInventory();
        k.server.getPluginManager().callEvent(new InventoryClickEvent(view, TestSlots.of(view, open), open, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        k.tick(60);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "oneblock:starter").join());
        assertEquals(0, items(p));
    }

    @Test
    void survivalCrateCannotBeOpenedInOneBlockAndViceVersa() {
        k.oneblock = mock;
        PlayerMock p = k.player("Alex", k.oneblockWorld);
        grant(p, "oneblock:starter");
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "common").join());
        k.controller.open(p, "common");
        k.tick(60);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join());
        assertEquals(0, items(p));
        // main menu in OneBlock lists only OneBlock crates
        k.controller.openMain(p, 0);
        k.tick(2);
        GuiHolder h = (GuiHolder) p.getOpenInventory().getTopInventory().getHolder();
        assertNotNull(h);
        assertEquals(RewardRealm.ONEBLOCK, h.scope().realm());
        for (int i = 0; i < 54; i++) {
            String a = h.actionAt(i);
            if (a != null && a.startsWith("crate:")) {
                assertTrue(a.startsWith("crate:oneblock:"), a);
            }
        }
        assertFalse(k.kit.catalog.forRealm(RewardRealm.ONEBLOCK).isEmpty());
    }
}
