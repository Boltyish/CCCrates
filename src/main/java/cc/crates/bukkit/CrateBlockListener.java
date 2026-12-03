package cc.crates.bukkit;

import cc.crates.realm.RealmGate.Scope;
import java.util.Iterator;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * Physical crate blocks: interaction opens the preview of THAT crate only for a verified player of the matching realm;
 * the block cannot be broken, moved by pistons, burnt or exploded. Removal is an owner command.
 */
public final class CrateBlockListener implements Listener {
    private final PlacementStore store;
    private final CrateController controller;

    public CrateBlockListener(PlacementStore store, CrateController controller) {
        this.store = store;
        this.controller = controller;
    }

    private boolean isCrate(Block b) {
        return store.at(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()) != null;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null || (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.LEFT_CLICK_BLOCK)) {
            return;
        }
        Block b = e.getClickedBlock();
        PlacementStore.Placement pl = store.at(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        if (pl == null) {
            return;
        }
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setCancelled(true);
        if (e.getHand() != null && e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
            return;
        }
        Optional<Scope> sc = controller.realms().scopeOf(e.getPlayer());
        if (sc.isEmpty() || sc.get().realm() != pl.realm()) {
            Msg.bad(e.getPlayer(), "This crate is not available to you here.");
            return;
        }
        controller.openPreview(e.getPlayer(), pl.crateId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBreak(BlockBreakEvent e) {
        if (isCrate(e.getBlock())) {
            e.setCancelled(true);
            Msg.bad(e.getPlayer(), "Crate blocks can only be removed by the owner (/crates admin remove).");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityExplode(EntityExplodeEvent e) {
        Iterator<Block> it = e.blockList().iterator();
        while (it.hasNext()) {
            if (isCrate(it.next())) {
                it.remove();
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::isCrate);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBurn(BlockBurnEvent e) {
        if (isCrate(e.getBlock())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) {
            if (isCrate(b)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) {
            if (isCrate(b)) {
                e.setCancelled(true);
                return;
            }
        }
    }
}
