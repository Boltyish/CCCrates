package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import cc.crates.gui.GuiHolder;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** GUI + redemption flows with real components under MockBukkit (auth/group adapters are test doubles). */
class GuiFlowTest {
    private BukkitKit k;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
    }

    @AfterEach
    void down() {
        k.close();
    }

    private static GuiHolder gui(PlayerMock p) {
        InventoryView v = p.getOpenInventory();
        if (v == null || v.getTopInventory() == null) {
            return null;
        }
        return v.getTopInventory().getHolder() instanceof GuiHolder h ? h : null;
    }

    private void click(PlayerMock p, int slot, ClickType type) {
        InventoryView view = p.getOpenInventory();
        InventoryClickEvent e = new InventoryClickEvent(view, TestSlots.of(view, slot), slot, type, InventoryAction.PICKUP_ALL);
        k.server.getPluginManager().callEvent(e);
    }

    private int slotOf(GuiHolder h, String action) {
        for (int i = 0; i < 54; i++) {
            if (action.equals(h.actionAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private Scope scope(PlayerMock p) {
        return new Scope(p.getUniqueId(), RewardRealm.SURVIVAL);
    }

    private int countItems(PlayerMock p) {
        int n = 0;
        for (ItemStack s : p.getInventory().getContents()) {
            if (s != null && s.getType() != Material.AIR) {
                n += s.getAmount();
            }
        }
        return n;
    }

    @Test
    void lobbyPlayerGetsNoGui() {
        PlayerMock p = k.player("Lobbyist", k.lobby);
        k.controller.openMain(p, 0);
        k.tick(2);
        assertEquals(null, gui(p));
        assertTrue(p.nextMessage() != null, "player is told why");
    }

    @Test
    void unauthenticatedPlayerGetsNoGui() {
        PlayerMock p = k.player("Anon", k.survival);
        k.authenticated.remove("Anon");
        k.controller.openMain(p, 0);
        k.tick(2);
        assertEquals(null, gui(p));
    }

    @Test
    void mainMenuListsOnlySurvivalCratesAndPages() {
        PlayerMock p = k.player("Alex", k.survival);
        k.controller.openMain(p, 0);
        k.tick(2);
        GuiHolder h = gui(p);
        assertNotNull(h);
        assertEquals(GuiHolder.Type.MAIN, h.type());
        assertEquals(RewardRealm.SURVIVAL, h.scope().realm());
        long crateSlots = java.util.stream.IntStream.range(0, 54).filter(i -> h.actionAt(i) != null && h.actionAt(i).startsWith("crate:")).count();
        assertEquals(28, crateSlots, "first page is full");
        assertTrue(slotOf(h, "page:1") >= 0, "second page exists (33 survival crates)");
        k.controller.openMain(p, 1);
        k.tick(2);
        GuiHolder h2 = gui(p);
        long page2 = java.util.stream.IntStream.range(0, 54).filter(i -> h2.actionAt(i) != null && h2.actionAt(i).startsWith("crate:")).count();
        assertEquals(5, page2);
        for (int i = 0; i < 54; i++) {
            String a = h2.actionAt(i);
            if (a != null && a.startsWith("crate:")) {
                assertFalse(a.contains("oneblock"), "no OneBlock crate in Survival GUI");
            }
        }
    }

    @Test
    void previewShowsEightOutcomesWithOddsAndNoOpenWithoutKey() {
        PlayerMock p = k.player("Alex", k.survival);
        k.controller.openPreview(p, "common");
        k.tick(2);
        GuiHolder h = gui(p);
        assertEquals(GuiHolder.Type.PREVIEW, h.type());
        int shown = 0;
        for (int slot : cc.crates.gui.Guis.PREVIEW_SLOTS) {
            ItemStack it = p.getOpenInventory().getTopInventory().getItem(slot);
            assertNotNull(it);
            assertTrue(it.getItemMeta().getDisplayName().contains("%"), "each prize shows its chance");
            shown++;
        }
        assertEquals(8, shown);
        assertEquals(-1, slotOf(h, "open:common"), "no key: no open button");
    }

    @Test
    void oneBlockCrateIsNotAvailableToSurvivalPlayer() {
        PlayerMock p = k.player("Alex", k.survival);
        k.controller.openPreview(p, "oneblock:starter");
        k.tick(2);
        assertEquals(null, gui(p));
    }

    @Test
    void guiClicksAndDragsAreCancelledAndNeverMoveItems() {
        PlayerMock p = k.player("Alex", k.survival);
        k.controller.openMain(p, 0);
        k.tick(2);
        InventoryView view = p.getOpenInventory();
        InventoryClickEvent e = new InventoryClickEvent(view, TestSlots.of(view, 0), 0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        k.server.getPluginManager().callEvent(e);
        assertTrue(e.isCancelled());
        InventoryClickEvent shift = new InventoryClickEvent(view, TestSlots.of(view, 60), 60, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        k.server.getPluginManager().callEvent(shift);
        assertTrue(shift.isCancelled(), "shift-click from own inventory into the GUI is cancelled too");
    }

    @Test
    void openingConsumesOneKeyPersistsPrizeAndDeliversExactlyOnce() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join());
        k.controller.open(p, "common");
        k.tick(60);
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join());
        assertTrue(countItems(p) > 0, "prize delivered");
        assertEquals(1, k.service().claims(scope(p), Claim.State.DELIVERED).join().size());
        assertEquals(0, k.service().claims(scope(p), Claim.State.PENDING).join().size());
        // a second claim attempt finds nothing: no duplicate delivery
        int before = countItems(p);
        k.controller.claimPending(p);
        k.tick(5);
        assertEquals(before, countItems(p));
    }

    @Test
    void rapidDoubleOpenConsumesOnlyOneKey() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 2);
        k.controller.open(p, "common");
        k.controller.open(p, "common");
        k.tick(60);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join(), "second open was blocked while the first was in flight");
    }

    @Test
    void closingTheGuiMidAnimationNeverLosesOrDuplicatesThePrize() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        k.controller.open(p, "common");
        k.tick(6);
        assertNotNull(gui(p));
        p.closeInventory();
        k.tick(80);
        assertEquals(1, k.service().claims(scope(p), Claim.State.DELIVERED).join().size());
        assertTrue(countItems(p) > 0);
    }

    @Test
    void leavingTheRealmMidAnimationParksThePrizeInThePendingMailbox() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        k.controller.open(p, "common");
        k.tick(6);
        p.teleport(k.lobby.getSpawnLocation());
        k.tick(80);
        assertEquals(0, countItems(p), "nothing is ever given in the lobby");
        assertEquals(1, k.service().claims(scope(p), Claim.State.PENDING).join().size());
        // come back, let the transition settle, claim
        p.teleport(k.survival.getSpawnLocation());
        k.transitions.begin(p);
        k.kit.clock.advanceSeconds(3);
        k.controller.claimPending(p);
        k.tick(5);
        assertTrue(countItems(p) > 0);
        assertEquals(1, k.service().claims(scope(p), Claim.State.DELIVERED).join().size());
    }

    @Test
    void fullInventoryKeepsPrizePendingUntilThereIsRoom() {
        PlayerMock p = k.player("Alex", k.survival);
        for (int i = 0; i < 36; i++) {
            p.getInventory().setItem(i, new ItemStack(Material.COBBLESTONE, 64));
        }
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        k.controller.open(p, "common");
        k.tick(80);
        assertEquals(1, k.service().claims(scope(p), Claim.State.PENDING).join().size());
        assertEquals(36 * 64, countItems(p), "nothing dropped on the floor, nothing replaced");
        assertTrue(p.getWorld().getEntities().stream().noneMatch(e -> e instanceof org.bukkit.entity.Item));
        p.getInventory().clear();
        k.controller.claimPending(p);
        k.tick(5);
        assertTrue(countItems(p) > 0);
        assertEquals(1, k.service().claims(scope(p), Claim.State.DELIVERED).join().size());
    }

    @Test
    void staleGuiClickAfterRealmChangeRedeemsNothing() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        k.controller.openPreview(p, "common");
        k.tick(2);
        GuiHolder h = gui(p);
        int open = slotOf(h, "open:common");
        assertTrue(open >= 0);
        InventoryView staleView = p.getOpenInventory();
        // player moves to the lobby; the old GUI object is still referenced by an in-flight click packet
        p.teleport(k.lobby.getSpawnLocation());
        InventoryClickEvent e = new InventoryClickEvent(staleView, TestSlots.of(staleView, open), open, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        k.server.getPluginManager().callEvent(e);
        k.tick(10);
        assertEquals(1, k.service().balance(p.getUniqueId(), RewardRealm.SURVIVAL, "common").join(), "key untouched");
        assertEquals(0, k.service().claims(scope(p), Claim.State.PENDING).join().size());
    }

    @Test
    void sameKeysInAnotherRealmAreInvisibleHere() {
        PlayerMock p = k.player("Alex", k.survival);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        assertEquals(0, k.service().balance(p.getUniqueId(), RewardRealm.ONEBLOCK, "common").join());
        k.controller.open(p, "oneblock:starter");
        k.tick(10);
        assertEquals(0, countItems(p));
    }

    @SuppressWarnings("unused")
    private static final List<Object> UNUSED = List.of(InventoryType.CHEST);
}
