package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.Kit;
import cc.crates.api.RewardRealm;
import cc.crates.challenge.Metric;
import cc.crates.gui.GuiHolder;
import cc.crates.realm.RealmGate.Scope;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChallengeGuiTest {
    private BukkitKit k;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit(y -> {
            y.set("challenges.enabled", true);
            Kit.enableSource("miner", "common", "weekly").accept(y);
        });
    }

    @AfterEach
    void down() {
        k.close();
    }

    private Scope scope(PlayerMock p) {
        return new Scope(p.getUniqueId(), RewardRealm.SURVIVAL);
    }

    private void add(PlayerMock p, Metric m, int n) {
        Map<Metric, Integer> d = new EnumMap<>(Metric.class);
        d.put(m, n);
        k.engine.record(scope(p), d).join();
    }

    private GuiHolder gui(PlayerMock p) {
        InventoryView v = p.getOpenInventory();
        return v != null && v.getTopInventory() != null && v.getTopInventory().getHolder() instanceof GuiHolder h ? h : null;
    }

    private int slot(GuiHolder h, String action) {
        for (int i = 0; i < 54; i++) {
            if (action.equals(h.actionAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private void click(PlayerMock p, int slot) {
        InventoryView v = p.getOpenInventory();
        k.server.getPluginManager().callEvent(new InventoryClickEvent(v, TestSlots.of(v, slot), slot, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        k.tick(3);
    }

    @Test
    void notActiveWhenTheOwnerHasNotEnabledChallenges() {
        k.reconfigure(y -> y.set("challenges.enabled", false));
        PlayerMock p = k.player("Alex", k.survival);
        k.challengeGui.open(p);
        k.tick(2);
        assertNull(gui(p));
    }

    @Test
    void lobbyPlayersGetNoChallengeGui() {
        PlayerMock p = k.player("Alex", k.lobby);
        k.challengeGui.open(p);
        k.tick(2);
        assertNull(gui(p));
    }

    @Test
    void completedObjectiveCanBeRedeemedExactlyOnceAndMintsOneKey() {
        PlayerMock p = k.player("Alex", k.survival);
        add(p, Metric.ORE_MINED, 100);
        k.challengeGui.open(p);
        k.tick(2);
        GuiHolder h = gui(p);
        assertNotNull(h);
        assertEquals(GuiHolder.Type.CHALLENGES, h.type());
        int s = slot(h, "obj:miner_ores");
        assertTrue(s >= 0);
        click(p, s);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
        // the GUI was refreshed; a second click (or a double-click race) cannot mint again
        GuiHolder h2 = gui(p);
        assertNotNull(h2);
        click(p, slot(h2, "obj:miner_ores"));
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
    }

    @Test
    void incompleteObjectiveMintsNothing() {
        PlayerMock p = k.player("Alex", k.survival);
        add(p, Metric.ORE_MINED, 99);
        k.challengeGui.open(p);
        k.tick(2);
        click(p, slot(gui(p), "obj:miner_ores"));
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
    }

    @Test
    void basicObjectivesFeedProgressionCratesThroughTheGui() {
        PlayerMock p = k.player("Alex", k.survival);
        add(p, Metric.ORE_MINED, 100);
        add(p, Metric.CROP_HARVESTED, 256);
        add(p, Metric.BLOCK_PLACED, 256);
        k.challengeGui.open(p);
        k.tick(2);
        GuiHolder h = gui(p);
        click(p, slot(h, "prog:common"));
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join(), "3 basic completions = 1 common key");
    }

    @Test
    void wrongRealmClickOnAStaleChallengeGuiRedeemsNothing() {
        PlayerMock p = k.player("Alex", k.survival);
        add(p, Metric.ORE_MINED, 100);
        k.challengeGui.open(p);
        k.tick(2);
        int s = slot(gui(p), "obj:miner_ores");
        InventoryView stale = p.getOpenInventory();
        p.teleport(k.lobby.getSpawnLocation());
        k.server.getPluginManager().callEvent(new InventoryClickEvent(stale, TestSlots.of(stale, s), s, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        k.tick(3);
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
    }

    @Test
    void cappedRedemptionConsumesNothing() {
        PlayerMock p = k.player("Alex", k.survival);
        // fill the miner cap with admin-visible grants through the normal gate, then complete the objective
        int cap = 0;
        while (k.producers.internalGrant(p.getUniqueId(), RewardRealm.SURVIVAL, "miner", "fill" + cap).join().minted()) {
            cap++;
            if (cap > 10) {
                break;
            }
        }
        assertTrue(cap >= 1 && cap <= 10);
        add(p, Metric.ORE_MINED, 100);
        k.challengeGui.open(p);
        k.tick(2);
        int before = k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join();
        click(p, slot(gui(p), "obj:miner_ores"));
        assertEquals(before, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "miner").join());
        var snap = k.engine.snapshot(scope(p)).join();
        var view = snap.objectives().stream().filter(v -> v.def().id().equals("miner_ores")).findFirst().orElseThrow();
        assertTrue(view.completed() && !view.claimed(), "entitlement stays available for after the cap resets");
    }
}
