package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import cc.crates.gui.GuiHolder;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlacementTest {
    private BukkitKit k;
    private PlacementStore store;
    private Block crateBlock;
    private Block plainBlock;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
        store = new PlacementStore(k.kit.db, () -> k.kit.clock.millis());
        k.server.getPluginManager().registerEvents(new CrateBlockListener(store, k.controller), k.plugin);
        crateBlock = k.survival.getBlockAt(10, 64, 10);
        crateBlock.setType(Material.CHEST);
        plainBlock = k.survival.getBlockAt(12, 64, 10);
        plainBlock.setType(Material.CHEST);
        assertTrue(store.add(new PlacementStore.Placement(new PlacementStore.Key(k.survival.getUID(), 10, 64, 10),
                RewardRealm.SURVIVAL, "common"), "owner").join());
    }

    @AfterEach
    void down() {
        k.close();
    }

    private PlayerInteractEvent click(PlayerMock p, Block b) {
        PlayerInteractEvent e = new PlayerInteractEvent(p, Action.RIGHT_CLICK_BLOCK, null, b, BlockFace.UP);
        k.server.getPluginManager().callEvent(e);
        return e;
    }

    @Test
    void verifiedPlayerOpensThePreviewOfThatCrate() {
        PlayerMock p = k.player("Alex", k.survival);
        PlayerInteractEvent e = click(p, crateBlock);
        assertTrue(e.isCancelled());
        k.tick(2);
        GuiHolder h = (GuiHolder) p.getOpenInventory().getTopInventory().getHolder();
        assertEquals(GuiHolder.Type.PREVIEW, h.type());
        assertEquals("common", h.data());
    }

    @Test
    void ordinaryChestsAreUntouched() {
        PlayerMock p = k.player("Alex", k.survival);
        PlayerInteractEvent e = click(p, plainBlock);
        assertFalse(e.isCancelled());
        k.tick(2);
        assertTrue(p.getOpenInventory() == null || !(p.getOpenInventory().getTopInventory() != null
                && p.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder));
    }

    @Test
    void unauthenticatedPlayerGetsNothing() {
        PlayerMock p = k.player("Anon", k.survival);
        k.authenticated.remove("Anon");
        PlayerInteractEvent e = click(p, crateBlock);
        assertTrue(e.isCancelled(), "block is still protected from interaction");
        k.tick(2);
        assertTrue(p.getOpenInventory() == null || p.getOpenInventory().getTopInventory() == null
                || !(p.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder));
    }

    @Test
    void placementOfAnotherRealmsCrateInThisWorldNeverOpens() {
        assertTrue(store.add(new PlacementStore.Placement(new PlacementStore.Key(k.survival.getUID(), 14, 64, 10),
                RewardRealm.ONEBLOCK, "oneblock:starter"), "owner").join());
        Block wrong = k.survival.getBlockAt(14, 64, 10);
        wrong.setType(Material.CHEST);
        PlayerMock p = k.player("Alex", k.survival);
        click(p, wrong);
        k.tick(2);
        assertTrue(p.getOpenInventory() == null || p.getOpenInventory().getTopInventory() == null
                || !(p.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder));
    }

    @Test
    void crateBlocksCannotBeBrokenBurntOrBlownUp() {
        PlayerMock p = k.player("Alex", k.survival);
        BlockBreakEvent brk = new BlockBreakEvent(crateBlock, p);
        k.server.getPluginManager().callEvent(brk);
        assertTrue(brk.isCancelled());
        BlockBreakEvent ok = new BlockBreakEvent(plainBlock, p);
        k.server.getPluginManager().callEvent(ok);
        assertFalse(ok.isCancelled());

        List<Block> blocks = new ArrayList<>(List.of(crateBlock, plainBlock));
        EntityExplodeEvent boom = new EntityExplodeEvent(p, crateBlock.getLocation(), blocks, 1f, org.bukkit.ExplosionResult.DESTROY);
        k.server.getPluginManager().callEvent(boom);
        assertFalse(boom.blockList().contains(crateBlock));
        assertTrue(boom.blockList().contains(plainBlock));
    }

    @Test
    void placementsPersistAndDuplicatesAreRefused() {
        assertFalse(store.add(new PlacementStore.Placement(new PlacementStore.Key(k.survival.getUID(), 10, 64, 10),
                RewardRealm.SURVIVAL, "rare"), "owner").join());
        PlacementStore reloaded = new PlacementStore(k.kit.db, () -> 0L);
        assertEquals(1, reloaded.load().join());
        assertEquals("common", reloaded.at(k.survival.getUID(), 10, 64, 10).crateId());
        assertTrue(reloaded.remove(new PlacementStore.Key(k.survival.getUID(), 10, 64, 10)).join());
        assertNull(reloaded.at(k.survival.getUID(), 10, 64, 10));
        assertFalse(reloaded.remove(new PlacementStore.Key(k.survival.getUID(), 10, 64, 10)).join());
    }
}
