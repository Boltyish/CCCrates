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
            x.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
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
        Screen s = new Screen("&2&lVote for the server", 5, false);
        boolean in = pl.links().authenticated(p);
        List<Site> sites = pl.settings().sites();
        long now = System.currentTimeMillis();
        try {
            for (int i = 0; i < Math.min(sites.size(), 7); i++) {
                Site site = sites.get(i);
                List<String> l = new ArrayList<>(List.of(site.note(), ""));
                if (in) {
                    long next = pl.votes().last(site, p.getName()) + site.hours() * 3_600_000L - Votes.SLACK;
                    l.add(next <= now ? "&aYou can vote now" : "&eVoted. Again in about " + Txt.span(next - now));
                }
                l.add(site.reward() ? "&7Reward: &f1 Vote Crate Key &7per vote" : "&7No reward: this site's rules forbid it");
                l.add(""); l.add("&eClick for the link");
                s.set(10 + i, icon(site.icon()), "&a" + site.name(), l, q -> { q.closeInventory(); link(q, site); });
            }
            if (in) week(s, pl.streaks().streak(p.getUniqueId()));
            s.set(29, Material.BOOK, "&fHow to vote", List.of("&71. Click a site above, then the link in chat.",
                "&72. On the website, type your name exactly: &f" + p.getName(), "&73. Send the vote. Every site counts, as often as it lets you vote.",
                "&7That is all. Not online? The vote waits and is paid when you log in."), null);
            s.set(31, Material.CHEST, "&6Streak rewards", in ? rewards(p) : List.of("Log in first to see your streak."), in ? this::claim : null);
            s.set(33, Material.TRIPWIRE_HOOK, "&fYour vote rewards", in ? status(p, keys, now) : List.of("Log in first to see your rewards."), null);
        } catch (SQLException e) { broken(p, e); return; }
        p.openInventory(s.frame().inv);
    }

    private List<String> status(Player p, int keys, long now) throws SQLException {
        long week = Votes.weekStart(now, 0);
        long wait = pl.votes().count("account = ? AND state = 'PENDING'", p.getUniqueId().toString());
        List<String> l = new ArrayList<>();
        l.add("&7Vote keys earned this week: &f" + pl.votes().count("account = ? AND state = 'GRANTED' AND settled >= ?", p.getUniqueId().toString(), week));
        if (keys >= 0) l.add("&7Unused Vote Crate Keys: &f" + keys);
        if (wait > 0) l.add("&7Votes waiting for a reward: &f" + wait);
        l.add("&7Your votes in total: &f" + pl.votes().count("account = ? AND " + Votes.VALID, p.getUniqueId().toString()));
        l.add("");
        l.add("&7Every vote on every site gives 1 key. There is no weekly limit.");
        l.add("&7Open keys with &f/crates &7in Survival.");
        return l;
    }

    /** Seven panes: done, today, still to come. */
    private void week(Screen s, Streaks.Streak k) {
        int done = k.progress();
        for (int i = 1; i <= Streaks.WEEK; i++) {
            boolean next = i == done + 1 && !k.today();
            s.set(18 + i, i <= done ? Material.LIME_STAINED_GLASS_PANE : next ? Material.YELLOW_STAINED_GLASS_PANE : Material.WHITE_STAINED_GLASS_PANE,
                (i <= done ? "&a" : next ? "&e" : "&7") + "Day " + i + (i == Streaks.WEEK ? ": reward" : ""), List.of(i <= done ? "&aDone" : next ? "&eVote today to fill this day" : "&7Still to come"), null);
        }
    }

    private List<String> rewards(Player p) throws SQLException {
        java.util.UUID id = p.getUniqueId();
        Streaks.Streak k = pl.streaks().streak(id);
        return List.of("&7Voting streak: &f" + Txt.plural(k.days(), "day") + " &7(" + k.progress() + " of " + Streaks.WEEK + ")",
            k.today() ? "&aToday's vote counted" : "&eNo vote counted today yet", "",
            "&7Unclaimed armor trim templates: &f" + pl.streaks().waiting(id, Streaks.Part.TRIM), "&7Unclaimed trim materials: &f" + pl.streaks().waiting(id, Streaks.Part.MATERIAL), "",
            "&7One vote on any site counts for the day. More votes that day still give keys.",
            "&7Every " + Streaks.WEEK + " days in a row: 1 armor trim template and " + Claims.amount(Streaks.Part.MATERIAL) + " of a trim material, both your choice.",
            "&7Miss a day and the streak starts again. Earned rewards stay until you claim them. A new day starts at midnight Pacific Time.", "", "&eClick to choose and claim");
    }

    // ------------------------------------------------------------------ claiming streak rewards

    void claim(Player p) {
        try {
            Screen s = new Screen("&2&lStreak rewards", 6, false);
            long trims = pl.streaks().waiting(p.getUniqueId(), Streaks.Part.TRIM), mats = pl.streaks().waiting(p.getUniqueId(), Streaks.Part.MATERIAL);
            String no = pl.claims().blocked(p);
            s.set(4, Material.CHEST, "&6Unclaimed rewards", List.of("&7Armor trim templates: &f" + trims, "&7Trim materials: &f" + mats, "", no == null ? "&aClick an item below to choose it." : "&e" + no), null);
            int i = 9;
            for (Material m : Claims.TRIMS) if (i < 27) choice(s, i++, Streaks.Part.TRIM, m, trims);
            int[] at = {29, 30, 31, 32, 33, 38, 39, 40, 41, 42};
            for (i = 0; i < at.length; i++) choice(s, at[i], Streaks.Part.MATERIAL, Claims.MATERIALS.get(i), mats);
            s.set(49, Material.ARROW, "&fBack", List.of(), this::vote);
            p.openInventory(s.frame().inv);
        } catch (SQLException e) { broken(p, e); }
    }

    private void choice(Screen s, int slot, Streaks.Part part, Material m, long open) {
        s.set(slot, m, (open > 0 ? "&a" : "&7") + (Claims.amount(part) > 1 ? Claims.amount(part) + " " : "") + Claims.name(m), List.of(open > 0 ? "&eClick to choose" : "&7Vote " + Streaks.WEEK + " days in a row to earn one"), open > 0 ? p -> sure(p, part, m) : null);
    }

    private void sure(Player p, Streaks.Part part, Material m) {
        Screen s = new Screen("&2&lTake this one?", 3, false);
        s.set(11, Material.LIME_WOOL, "&aYes, take it", List.of("You get " + Claims.amount(part) + " " + Claims.name(m) + ". This cannot be changed later."), q -> { q.closeInventory(); pl.claims().take(q, part, m); });
        s.set(13, m, "&f" + Claims.name(m), List.of(), null);
        s.set(15, Material.RED_WOOL, "&cNo, go back", List.of(), this::claim);
        p.openInventory(s.frame().inv);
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
            case COUNTED -> Material.LIGHT_BLUE_DYE;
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
