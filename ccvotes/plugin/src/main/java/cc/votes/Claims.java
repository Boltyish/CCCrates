package cc.votes;

import cc.votes.Streaks.Open;
import cc.votes.Streaks.Part;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Hands out streak rewards. Main thread only. Order: save the player, reserve the part, give the item, save the player, close the claim. After a
 * crash the player's saved inventory therefore holds either exactly the old number of that item or one more, and that decides the open claim.
 */
final class Claims implements Listener {
    /** The materials that can colour an armor trim, without netherite. */
    static final List<Material> MATERIALS = List.of(Material.IRON_INGOT, Material.COPPER_INGOT, Material.GOLD_INGOT, Material.REDSTONE, Material.LAPIS_LAZULI,
        Material.EMERALD, Material.DIAMOND, Material.QUARTZ, Material.AMETHYST_SHARD, Material.RESIN_BRICK);
    private static final String TRIM = "_ARMOR_TRIM_SMITHING_TEMPLATE";
    /** Too rare for a weekly reward (Owner's decision). */
    private static final Set<String> TOO_RARE = Set.of("SILENCE", "WARD", "EYE", "VEX", "SPIRE");
    /** The armor trim templates players can choose. The menu and the claim check both use this list. The Netherite Upgrade is not an armor trim. */
    static final List<Material> TRIMS = Arrays.stream(Material.values()).filter(m -> !m.isLegacy() && m.name().endsWith(TRIM) && !TOO_RARE.contains(m.name().replace(TRIM, ""))).toList();
    /** MyWorlds swaps inventories when a player changes worlds. Nothing is handed out until that is over. */
    private static final long SETTLE = 2_000;

    private final CCVotes pl;
    private final Map<UUID, Long> moved = new HashMap<>();
    private final List<Open> unfinished = new ArrayList<>();

    Claims(CCVotes pl) throws SQLException {
        this.pl = pl;
        unfinished.addAll(pl.streaks().unfinished());
        if (!unfinished.isEmpty()) pl.getLogger().warning(Txt.plural(unfinished.size(), "streak claim") + " did not finish before the last stop. Each is checked when its player is back in the same place.");
    }

    static List<Material> choices(Part p) { return p == Part.TRIM ? TRIMS : MATERIALS; }
    static String name(Material m) {
        if (m == Material.QUARTZ) return "Nether Quartz";
        StringBuilder b = new StringBuilder();
        for (String w : m.name().replace("_SMITHING_TEMPLATE", "").toLowerCase(Locale.ROOT).split("_")) b.append(b.isEmpty() ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        return b.toString();
    }

    @EventHandler(priority = EventPriority.LOWEST) public void join(PlayerJoinEvent e) { touch(e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) public void world(PlayerChangedWorldEvent e) { touch(e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) public void respawn(PlayerRespawnEvent e) { touch(e.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent e) { moved.remove(e.getPlayer().getUniqueId()); }
    private void touch(Player p) { moved.put(p.getUniqueId(), System.currentTimeMillis()); }

    /** The inventory group a player is in, or null when items cannot be claimed there. */
    private String place(Player p) {
        for (Map.Entry<String, List<String>> e : pl.claimWorlds().entrySet()) if (e.getValue().contains(p.getWorld().getName())) return e.getKey();
        return null;
    }

    /** Why this player cannot take an item right now, or null. */
    String blocked(Player p) {
        if (!pl.links().authenticated(p)) return "Log in first.";
        if (place(p) == null) return "Go to " + String.join(" or ", pl.claimWorlds().keySet()) + " to claim. The item goes into the inventory you have there.";
        if (p.isDead()) return "Respawn first.";
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) return "Switch to Survival mode first.";
        if (System.currentTimeMillis() - moved.getOrDefault(p.getUniqueId(), 0L) < SETTLE) return "One moment, your inventory is still loading. Try again.";
        return unfinished.stream().anyMatch(o -> o.account().equals(p.getUniqueId())) ? "An earlier claim is still being checked. Go back to where you made it, then try again." : null;
    }

    private static int count(Player p, Material m) {
        int n = 0;
        for (ItemStack i : p.getInventory().getContents()) if (i != null && i.getType() == m) n += i.getAmount();
        return n;
    }
    private static boolean fits(Player p, ItemStack it) {
        int room = 0;
        for (ItemStack s : p.getInventory().getStorageContents()) {
            if (s == null || s.isEmpty()) return true;
            if (s.isSimilar(it)) room += s.getMaxStackSize() - s.getAmount();
        }
        return room >= it.getAmount();
    }

    /** How many of the chosen item one reward gives. */
    static int amount(Part p) { return p == Part.TRIM ? 1 : 4; }

    /** Gives the whole reward, or nothing and says why not. The reward stays saved in every case where nothing was given. */
    void take(Player p, Part part, Material m) {
        if (!choices(part).contains(m)) return;
        check();
        String no = blocked(p);
        if (no != null) { Txt.to(p, no + " Your reward stays saved."); return; }
        ItemStack it = new ItemStack(m, amount(part));
        if (!fits(p, it)) { Txt.to(p, "&eYour inventory is full. &7Free one slot and claim again. Your reward stays saved."); return; }
        Open o = null;
        try {
            p.saveData();
            o = pl.streaks().begin(p.getUniqueId(), part, m.name(), place(p), count(p, m));
            if (o == null) { Txt.to(p, "You have no unclaimed reward of this kind."); return; }
            if (!p.getInventory().addItem(it).isEmpty()) { pl.streaks().release(o); Txt.to(p, "&eYour inventory is full. &7Your reward stays saved."); return; }
            p.saveData();
            pl.streaks().finish(o);
        } catch (SQLException e) {
            if (o != null) unfinished.add(o);
            pl.getLogger().log(Level.WARNING, "streak claim of " + p.getName() + " could not be stored", e);
            Txt.to(p, "&cSomething went wrong. Your reward is safe and is checked again automatically.");
            return;
        }
        pl.getLogger().info("Streak reward " + o.reward() + ": " + p.getName() + " took " + amount(part) + " " + m.name() + " in " + o.place());
        Txt.to(p, "&aYou received " + amount(part) + " " + name(m) + ".");
    }

    /** Decides claims a crash left open, as soon as their player's inventory of that place is loaded. Does nothing when there are none. */
    void check() {
        for (Open o : List.copyOf(unfinished)) {
            Player p = Bukkit.getPlayer(o.account());
            if (p == null || p.isDead() || !o.place().equals(place(p)) || !pl.links().authenticated(p) || System.currentTimeMillis() - moved.getOrDefault(o.account(), 0L) < SETTLE) continue;
            Material m = Material.matchMaterial(o.item());
            boolean arrived = m != null && count(p, m) > o.before();
            try {
                if (arrived) pl.streaks().finish(o); else pl.streaks().release(o);
                unfinished.remove(o);
                pl.getLogger().info("Streak reward " + o.reward() + " of " + p.getName() + " after the interruption: " + o.item() + (arrived ? " had arrived" : " had not arrived and can be claimed again"));
            } catch (SQLException e) { pl.getLogger().log(Level.WARNING, "open streak claim " + o.reward() + " could not be closed", e); }
        }
    }
}
