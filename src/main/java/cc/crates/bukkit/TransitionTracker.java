package cc.crates.bukkit;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * MyWorlds swaps inventories on join / world change / respawn / teleport. After any of those the player counts as
 * "in transition" for the configured settle ticks; reward actions fail closed until it ends.
 */
public final class TransitionTracker implements Listener {
    private final Map<UUID, Long> readyAt = new ConcurrentHashMap<>();
    private final LongSupplier millis;
    private final IntSupplier settleTicks;

    public TransitionTracker(LongSupplier millis, IntSupplier settleTicks) {
        this.millis = millis;
        this.settleTicks = settleTicks;
    }

    public void begin(Player p) {
        readyAt.put(p.getUniqueId(), millis.getAsLong() + settleTicks.getAsInt() * 50L);
    }

    /**
     * Players never observed (join missed, e.g. plugin loaded mid-session) start their settle window on first sight, so
     * they are denied for the settle period only and never stay locked out for the whole session.
     */
    public boolean isSettled(Player p) {
        long now = millis.getAsLong();
        Long t = readyAt.get(p.getUniqueId());
        if (t == null) {
            long window = settleTicks.getAsInt() * 50L;
            readyAt.putIfAbsent(p.getUniqueId(), now + window);
            return window == 0;
        }
        return now >= t;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        begin(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        begin(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        begin(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (e.getTo() != null && e.getFrom().getWorld() != null && !e.getFrom().getWorld().equals(e.getTo().getWorld())) {
            begin(e.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        readyAt.remove(e.getPlayer().getUniqueId());
    }

    /** Mark everyone currently online as just-transitioned (plugin enable/reload). */
    public void beginAll(Iterable<? extends Player> players) {
        for (Player p : players) {
            begin(p);
        }
    }
}
