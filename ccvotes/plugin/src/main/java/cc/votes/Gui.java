package cc.votes;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;

/** Plain chest screens, so they work on every Java and Eaglercraft client. Nothing can be taken out or put in. */
final class Gui implements Listener {
    private static final int PER_PAGE = 45;
    private static final String WAITING = "state IN ('PENDING','FAILED','UNKNOWN')";
    private final CCVotes pl;

    Gui(CCVotes pl) { this.pl = pl; }

    private static final class Screen implements InventoryHolder {
        final Inventory inv;
        final boolean owner;
        final Map<Integer, Consumer<Player>> click = new HashMap<>();
        Screen(String title, int rows, boolean owner) { this.owner = owner; inv = Bukkit.createInventory(this, rows * 9, Txt.c(title)); }
        @Override public Inventory getInventory() { return inv; }
        Screen frame() { ItemStack g = item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of()); for (int i = 0; i < inv.getSize(); i++) if (inv.getItem(i) == null) inv.setItem(i, g); return this; }
        Screen set(int slot, Material m, String name, List<String> lore, Consumer<Player> c) { inv.setItem(slot, item(m, name, lore)); if (c != null) click.put(slot, c); return this; }
    }

    static ItemStack item(Material m, String name, List<String> lore) {
        ItemStack i = new ItemStack(m);
        i.editMeta(x -> {
            x.displayName(Txt.c(name));
            List<Component> l = new ArrayList<>();
            for (String s : lore) for (String w : wrap(s)) l.add(Txt.c(w));
            x.lore(l);
            x.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        });
        return i;
    }

    /** Breaks long lines at about 42 visible characters and repeats the colour they were in. */
    static List<String> wrap(String s) {
        List<String> out = new ArrayList<>();
        String color = "&7";
        StringBuilder b = new StringBuilder(s.startsWith("&") ? "" : color);
        int len = 0;
        for (String w : s.split(" ")) {
            int n = w.replaceAll("&[0-9a-f]", "").length();
            if (len > 0 && len + 1 + n > 42) { out.add(b.toString()); b = new StringBuilder(color); len = 0; }
            if (len > 0) { b.append(' '); len++; }
            b.append(w); len += n;
            int at = w.lastIndexOf('&');
            if (at >= 0 && at + 1 < w.length()) color = w.substring(at, at + 2);
        }
        out.add(b.toString());
        return out;
    }

    private static Material icon(String s) { Material m = Material.matchMaterial(s); return m != null && m.isItem() && !m.isAir() ? m : Material.PAPER; }

    // ------------------------------------------------------------------ /vote

    void vote(Player p) {
        pl.links().balance(p.getUniqueId()).thenAccept(n -> { if (pl.isEnabled()) Bukkit.getScheduler().runTask(pl, () -> { if (p.isOnline()) build(p, n); }); });
    }

    private void build(Player p, int keys) {
        Screen s = new Screen("&2&lVote for the server", 4, false);
        boolean in = pl.links().authenticated(p);
        List<Site> sites = pl.settings().sites();
        long now = System.currentTimeMillis();
        try {
            for (int i = 0; i < Math.min(sites.size(), 7); i++) {
                Site site = sites.get(i);
                List<String> l = new ArrayList<>(List.of(site.note(), ""));
                if (in) {
                    long next = pl.votes().last(site, p.getName()) + site.hours() * 3_600_000L;
                    l.add(next <= now ? "&aYou can vote now" : "&eVoted. Again in about " + Txt.span(next - now));
                }
                l.add(site.reward() ? "&7Counts for a Vote Crate Key" : "&7No reward: this site's rules forbid it");
                l.add(""); l.add("&eClick for the link");
                s.set(10 + i, icon(site.icon()), "&a" + site.name(), l, q -> { q.closeInventory(); link(q, site); });
            }
            s.set(29, Material.BOOK, "&fHow to vote", List.of("&71. Click a site above, then the link in chat.",
                "&72. On the website, type your name exactly: &f" + p.getName(), "&73. Send the vote. You can vote once a day on each site.",
                "&7Not online? The vote waits and is paid when you log in."), null);
            s.set(33, Material.TRIPWIRE_HOOK, "&fYour vote rewards", in ? status(p, keys, now) : List.of("Log in first to see your rewards."), null);
        } catch (SQLException e) { broken(p, e); return; }
        p.openInventory(s.frame().inv);
    }

    private List<String> status(Player p, int keys, long now) throws SQLException {
        long week = Votes.weekStart(now, 0);
        String id = p.getUniqueId().toString();
        boolean got = pl.votes().count("account = ? AND state = 'GRANTED' AND settled >= ?", id, week) > 0, limit = pl.votes().count("account = ? AND state = 'LIMIT' AND settled >= ?", id, week) > 0;
        long wait = pl.votes().count("name_lower = ? AND state = 'PENDING'", p.getName().toLowerCase(java.util.Locale.ROOT));
        List<String> l = new ArrayList<>();
        l.add(got ? "&aYou got a vote key this week" : limit ? "&eYour weekly key limit is reached" : "&7No vote key this week yet");
        if (keys >= 0) l.add("&7Unused Vote Crate Keys: &f" + keys);
        if (wait > 0) l.add("&7Votes waiting for a reward: &f" + wait);
        l.add("&7Your votes in total: &f" + pl.votes().count("name_lower = ? AND " + Votes.VALID, p.getName().toLowerCase(java.util.Locale.ROOT)));
        l.add("");
        l.add("&7The crates' weekly limits apply to vote keys. More votes still help the server.");
        l.add("&7New week: &f" + Txt.when(Votes.weekStart(now, 1)));
        l.add("&7Open keys with &f/crates &7in Survival.");
        return l;
    }

    private void link(Player p, Site s) {
        Txt.to(p, "&f" + s.name() + "&7: " + s.note());
        p.sendMessage(Txt.c("&b&n" + s.url()).clickEvent(ClickEvent.openUrl(s.url())).hoverEvent(HoverEvent.showText(Txt.c("&eOpen the voting page"))));
    }

    // ------------------------------------------------------------------ /votes (Owner)

    void owner(Player p) {
        pl.diagnose(checks -> {
            if (!p.isOnline() || !pl.links().owner(p)) return;
            try {
                long month = Votes.monthStart(System.currentTimeMillis());
                List<String> top = pl.votes().top(month, 10);
                Screen s = new Screen("&2&lVoting dashboard", 3, true);
                s.set(10, Material.PAPER, "&fStatistics", pl.stats(), null);
                s.set(11, Material.GOLD_INGOT, "&fTop voters this month", top.isEmpty() ? List.of("Nobody yet.") : top, null);
                s.set(13, Material.BOOK, "&fVote history", List.of("Every vote, newest first.", "", "&eClick to open"), q -> list(q, "1", "History", 0));
                s.set(14, Material.CLOCK, "&fPending rewards", List.of("&f" + pl.votes().count(WAITING) + " &7waiting, failed or unknown.", "", "&eClick to open"), q -> list(q, WAITING, "Pending", 0));
                s.set(16, Material.COMPARATOR, "&fDiagnostics", checks, this::owner);
                s.set(22, Material.HOPPER, "&fTry rewards again", List.of("Tries waiting and failed votes now, and checks unknown services against the current config.", "&7It can never pay a vote twice.", "", "&eClick to run"), q -> {
                    try { int n = pl.votes().retry(); pl.getLogger().info("[audit] " + q.getName() + " tried vote rewards again"); Txt.to(q, Txt.plural(n, "failed or unknown vote") + " tried again. Waiting votes were tried too."); owner(q); }
                    catch (SQLException e) { broken(q, e); }
                });
                p.openInventory(s.frame().inv);
            } catch (SQLException e) { broken(p, e); }
        });
    }

    private void list(Player p, String where, String title, int page) {
        try {
            List<Votes.Entry> l = pl.votes().page(where, PER_PAGE + 1, page * PER_PAGE);
            Screen s = new Screen("&2&l" + title + " &8page " + (page + 1), 6, true);
            for (int i = 0; i < Math.min(l.size(), PER_PAGE); i++) {
                Votes.Entry e = l.get(i);
                List<String> lore = new ArrayList<>(List.of("&7" + Txt.when(e.received()), "&7Site: &f" + pl.siteName(e.site()), "&7Service: &f" + CCVotes.printable(e.service()), "&7Result: &f" + explain(e.state())));
                if (!e.detail().isEmpty()) lore.add("&7" + CCVotes.printable(e.detail()));
                if (e.settled() > 0) lore.add("&7Settled: &f" + Txt.when(e.settled()));
                s.set(i, color(e.state()), "&f#" + e.id() + " " + CCVotes.printable(e.name()), lore, null);
            }
            s.set(45, Material.ARROW, "&fBack", List.of(), this::owner);
            if (page > 0) s.set(48, Material.ARROW, "&fNewer", List.of(), q -> list(q, where, title, page - 1));
            if (l.size() > PER_PAGE) s.set(50, Material.ARROW, "&fOlder", List.of(), q -> list(q, where, title, page + 1));
            p.openInventory(s.inv);
        } catch (SQLException e) { broken(p, e); }
    }

    private static String explain(Votes.State s) {
        return switch (s) {
            case PENDING -> "Waiting for the player's login or for CCCrates";
            case GRANTED -> "Vote Crate Key given";
            case LIMIT -> "Counted, weekly key limit reached";
            case COUNTED -> "Counted, site without rewards";
            case DUPLICATE -> "Duplicate, not counted";
            case UNKNOWN -> "Unknown service, not counted";
            case INVALID -> "Impossible player name, not counted";
            case FAILED -> "CCCrates refused, retry possible";
            case EXPIRED -> "Counted, nobody claimed it in time";
        };
    }

    private static Material color(Votes.State s) {
        return switch (s) {
            case GRANTED -> Material.LIME_DYE;
            case LIMIT, COUNTED -> Material.LIGHT_BLUE_DYE;
            case PENDING -> Material.YELLOW_DYE;
            case DUPLICATE, UNKNOWN, INVALID, EXPIRED -> Material.GRAY_DYE;
            case FAILED -> Material.RED_DYE;
        };
    }

    private void broken(Player p, SQLException e) { pl.getLogger().log(Level.WARNING, "vote screen failed", e); p.closeInventory(); Txt.to(p, "&cVotes cannot be read right now. Please tell an Owner."); }

    // ------------------------------------------------------------------ clicks

    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Screen s)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != s.inv) return;
        if (s.owner && !pl.links().owner(p)) { p.closeInventory(); return; }      // asked again on every click
        Consumer<Player> c = s.click.get(e.getSlot());
        if (c != null) Bukkit.getScheduler().runTask(pl, () -> { if (p.isOnline()) c.accept(p); });
    }

    @EventHandler public void drag(InventoryDragEvent e) { if (e.getView().getTopInventory().getHolder(false) instanceof Screen) e.setCancelled(true); }
}
