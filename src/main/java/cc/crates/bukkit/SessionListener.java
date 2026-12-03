package cc.crates.bukkit;

import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.CrateService;
import java.util.Optional;
import java.util.function.IntSupplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;

/**
 * Once a player's transition has settled, remember their VERIFIED account name (for username-based admin tools) and
 * tell them about waiting rewards. Also rebuilds the realm gate when worlds load or unload.
 */
public final class SessionListener implements Listener {
    private final Plugin plugin;
    private final RealmService realms;
    private final CrateService service;
    private final CrateController controller;
    private final IntSupplier settleTicks;

    public SessionListener(Plugin plugin, RealmService realms, CrateService service, CrateController controller, IntSupplier settleTicks) {
        this.plugin = plugin;
        this.realms = realms;
        this.service = service;
        this.controller = controller;
        this.settleTicks = settleTicks;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        later(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        later(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent e) {
        realms.rebuild();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent e) {
        Bukkit.getScheduler().runTask(plugin, realms::rebuild);
    }

    /** After enable/reload: record verified accounts of players who are already online. */
    public void sweepOnline() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            later(p);
        }
    }

    private void later(Player p) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) {
                return;
            }
            Optional<Scope> sc = realms.scopeOf(p);
            if (sc.isPresent()) {
                service.touchAccount(sc.get().account(), p.getName());
                controller.notifyPending(p);
            }
        }, settleTicks.getAsInt() + 10L);
    }
}
