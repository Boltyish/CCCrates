package cc.crates.gui;

import cc.crates.bukkit.CrateController;
import cc.crates.bukkit.Msg;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/**
 * Every click, drag and shift-click in or into one of our GUIs is cancelled. Each click re-derives the realm scope
 * from live verified facts and compares it with the scope the GUI was opened for, so a stale GUI never redeems anything.
 */
public final class GuiListener implements Listener {
    private final CrateController controller;
    private final ChallengeController challenges;

    public GuiListener(CrateController controller, ChallengeController challenges) {
        this.controller = controller;
        this.challenges = challenges;
    }

    private static GuiHolder holderOf(Inventory inv) {
        if (inv == null) {
            return null;
        }
        InventoryHolder h = inv.getHolder();
        return h instanceof GuiHolder g ? g : null;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        GuiHolder h = holderOf(e.getView().getTopInventory());
        if (h == null) {
            return;
        }
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) {
            return;
        }
        if (!controller.realms().mayRedeem(p, h.scope())) {
            p.closeInventory();
            Msg.bad(p, "That menu is no longer valid here.");
            return;
        }
        if (e.getClickedInventory() == null || holderOf(e.getClickedInventory()) != h) {
            return;
        }
        String action = h.actionAt(e.getSlot());
        if (action == null) {
            return;
        }
        boolean right = e.isRightClick();
        int colon = action.indexOf(':');
        String verb = colon < 0 ? action : action.substring(0, colon);
        String arg = colon < 0 ? "" : action.substring(colon + 1);
        switch (verb) {
            case "close" -> p.closeInventory();
            case "page" -> controller.openMain(p, parseInt(arg));
            case "back" -> controller.openMain(p, 0);
            case "pending" -> controller.openPending(p);
            case "crate" -> {
                if (right) {
                    controller.open(p, arg);
                } else {
                    controller.openPreview(p, arg);
                }
            }
            case "open" -> controller.open(p, arg);
            case "claim" -> controller.claimOne(p, h, arg);
            case "obj", "prog", "meta" -> challenges.click(p, h, verb, arg);
            case "ch-refresh" -> challenges.open(p);
            default -> { }
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent e) {
        if (holderOf(e.getView().getTopInventory()) != null) {
            e.setCancelled(true);
        }
    }

    private void closeIfOurs(Player p) {
        if (holderOf(p.getOpenInventory().getTopInventory()) != null) {
            p.closeInventory();
        }
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        closeIfOurs(e.getPlayer());
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        closeIfOurs(e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        closeIfOurs(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        closeIfOurs(e.getPlayer());
    }
}
