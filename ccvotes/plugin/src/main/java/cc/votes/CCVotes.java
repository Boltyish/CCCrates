package cc.votes;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/** Receives server list votes from NuVotifier, stores them, and asks CCCrates for one Vote Crate Key each. Keys and limits stay with CCCrates. */
public final class CCVotes extends JavaPlugin implements Listener {
    private volatile Votes.Settings settings;
    private String publicAddress = "";
    private Db db;
    private Votes votes;
    private Links links;
    private Gui gui;
    private Claims claims;
    private volatile Map<String, List<String>> claimWorlds = Map.of();
    /** Online players who have not proved their login yet. Empty most of the time, and then the timer does nothing. */
    private final Set<UUID> waiting = new HashSet<>();

    Votes votes() { return votes; }
    Votes.Settings settings() { return settings; }
    Links links() { return links; }
    Streaks streaks() { return votes.streaks(); }
    Claims claims() { return claims; }
    /** Name of the place players know, to its worlds. */
    Map<String, List<String>> claimWorlds() { return claimWorlds; }
    String publicAddress() { return publicAddress; }

    /** Runs before NuVotifier starts: it must never invent and print a token of its own. */
    @Override public void onLoad() { Votifier.prepare(getLogger()); }

    @Override public void onEnable() {
        saveDefaultConfig();
        links = new Links(this);
        try {
            load();
            db = new Db(new File(getDataFolder(), "votes.db"));
            votes = new Votes(db, this::settings, links::grant, this::settled, System::currentTimeMillis, getLogger());
            claims = new Claims(this);
        } catch (IOException | InvalidConfigurationException | SQLException | IllegalArgumentException e) {
            getLogger().log(Level.SEVERE, "CCVotes stays off: " + e.getMessage(), e);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        gui = new Gui(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(gui, this);
        Bukkit.getPluginManager().registerEvents(claims, this);
        if (Votifier.plugin() != null) Bukkit.getPluginManager().registerEvents(new Votifier.Receiver(this), this);
        else getLogger().warning("NuVotifier is not installed or did not start: no votes can arrive.");
        for (Player p : Bukkit.getOnlinePlayers()) waiting.add(p.getUniqueId());
        Bukkit.getScheduler().runTaskTimer(this, () -> { logins(); claims.check(); }, 40, 40);
        Bukkit.getScheduler().runTaskTimer(this, () -> quiet("sweep", () -> votes.sweep()), 200, 1200);
        Bukkit.getScheduler().runTask(this, () -> {      // after every plugin has started
            String k = links.keyProblem(), l = links.loginProblem();
            getLogger().info("Vote keys: " + (k == null ? "connected to CCCrates" : k) + (l == null ? "" : " | " + l));
        });
    }

    @Override public void onDisable() {
        if (links != null) links.close();
        if (db != null) try { db.close(); } catch (SQLException e) { getLogger().warning("database close: " + e); }
    }

    private void load() throws IOException, InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.load(new File(getDataFolder(), "config.yml"));
        List<Site> sites = new ArrayList<>();
        ConfigurationSection all = y.getConfigurationSection("sites");
        if (all != null) for (String id : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(id);
            if (s == null) throw new IllegalArgumentException("sites." + id + " is not a section");
            String url = s.getString("url", "");
            if (!url.startsWith("https://")) throw new IllegalArgumentException("sites." + id + ".url must start with https://");
            sites.add(new Site(id, s.getString("name", id), url, List.copyOf(s.getStringList("services")), Math.clamp(s.getInt("hours", 24), 0, 168), s.getBoolean("reward", false), s.getString("icon", "PAPER"), s.getString("note", "")));
        }
        settings = new Votes.Settings(List.copyOf(sites), Math.max(1, y.getInt("expire-days", 60)), Math.max(1, y.getInt("max-votes-per-hour", 500)));
        Map<String, List<String>> places = new LinkedHashMap<>();
        ConfigurationSection w = y.getConfigurationSection("claim-worlds");
        if (w != null) for (String place : w.getKeys(false)) places.put(place, List.copyOf(w.getStringList(place)));
        else places.put("Survival", List.of("world", "world_nether"));
        claimWorlds = java.util.Collections.unmodifiableMap(places);
        publicAddress = y.getString("public-address", "");
    }

    // ------------------------------------------------------------------ votes

    interface Sql { void run() throws SQLException; }
    void quiet(String what, Sql s) { try { s.run(); } catch (SQLException e) { getLogger().log(Level.WARNING, what + " failed", e); } }

    void receive(String service, String name, String stamp) {
        try {
            Votes.Entry e = votes.receive(service, name, stamp);
            if (e != null) getLogger().info("Vote " + e.id() + " from " + printable(e.service()) + " for " + printable(e.name()) + ": " + e.state() + (e.detail().isEmpty() ? "" : " (" + e.detail() + ")"));
        } catch (SQLException x) {
            getLogger().log(Level.SEVERE, "A VOTE COULD NOT BE STORED: " + printable(String.valueOf(service)) + " for " + printable(String.valueOf(name)), x);
        }
    }

    /** Vote fields come from outside: nothing but plain characters reaches the log or a screen. */
    static String printable(String s) { return s.replaceAll("[^\\x20-\\x7e]", "?").replace('&', '?'); }

    private void settled(Votes.Entry e) {
        getLogger().info("Vote " + e.id() + " for " + printable(e.name()) + " settled: " + e.state() + (e.detail().isEmpty() ? "" : " (" + e.detail() + ")"));
        if (!isEnabled()) return;
        Bukkit.getScheduler().runTask(this, () -> {
            Player p = e.account() == null ? null : Bukkit.getPlayer(e.account());
            if (p != null && !waiting.contains(p.getUniqueId()) && links.authenticated(p)) tell(p);
        });
    }

    private void tell(Player p) {
        quiet("news", () -> {
            List<Votes.Entry> l = votes.news(p.getUniqueId());
            long open = Math.max(streaks().waiting(p.getUniqueId(), Streaks.Part.TRIM), streaks().waiting(p.getUniqueId(), Streaks.Part.MATERIAL));
            if (open > 0) Txt.to(p, "&6You have " + Txt.plural(open, "unclaimed streak reward") + ". &7Claim with &f/vote&7.");
            if (l.isEmpty()) return;
            Txt.to(p, "Thank you for " + (l.size() == 1 ? "voting on &f" + siteName(l.get(0).site()) : "your &f" + l.size() + " votes") + "&7!");
            Txt.to(p, "&aYou got " + Txt.plural(l.size(), "Vote Crate Key") + ". &7Open with &f/crates &7in Survival. Voting streak: &f" + Txt.plural(streaks().streak(p.getUniqueId()).days(), "day") + "&7.");
        });
    }

    String siteName(String id) { Site s = settings.byId(id); return s == null ? id.isEmpty() ? "unknown site" : id : s.name(); }

    // ------------------------------------------------------------------ logins

    @EventHandler public void join(PlayerJoinEvent e) { waiting.add(e.getPlayer().getUniqueId()); }
    @EventHandler public void quit(PlayerQuitEvent e) { waiting.remove(e.getPlayer().getUniqueId()); }

    private void logins() {
        if (waiting.isEmpty()) return;
        for (UUID id : List.copyOf(waiting)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) { waiting.remove(id); continue; }
            if (!links.authenticated(p)) continue;
            waiting.remove(id);
            quiet("login of " + p.getName(), () -> votes.loggedIn(id, p.getName()));
            tell(p);
        }
    }

    // ------------------------------------------------------------------ commands

    /** Command blocks are not the console. */
    static boolean console(CommandSender s) { return s instanceof ConsoleCommandSender || s instanceof RemoteConsoleCommandSender; }

    @Override public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (cmd.getName().equals("vote")) {
            if (s instanceof Player p) gui.vote(p);
            else for (Site site : settings.sites()) Txt.to(s, "&f" + site.name() + "&7: " + site.url());
            return true;
        }
        if (s instanceof Player p) {
            if (links.owner(p)) gui.owner(p); else Txt.to(p, "This is only for verified Owners. To vote, use &f/vote&7.");
            return true;
        }
        if (!console(s)) return true;
        String sub = a.length == 0 ? "status" : a[0].toLowerCase(java.util.Locale.ROOT);
        try {
            switch (sub) {
                case "status" -> { stats().forEach(l -> Txt.to(s, l)); diagnose(l -> l.forEach(x -> Txt.to(s, x))); }
                case "history" -> show(s, a.length > 1 ? votes.page("name_lower = ?", 20, 0, a[1].toLowerCase(java.util.Locale.ROOT)) : votes.page("1", 20, 0));
                case "pending" -> show(s, votes.page("state IN ('PENDING','FAILED','UNKNOWN')", 50, 0));
                case "retry" -> Txt.to(s, Txt.plural(votes.retry(), "failed or unknown vote") + " tried again. Waiting votes were tried too.");
                case "reload" -> Txt.to(s, reload());
                case "token" -> {
                    if (a.length != 2) { Txt.to(s, "Usage: votes token <service>, for example: votes token Eaglercraft"); break; }
                    String problem = Votifier.newToken(a[1]);
                    Txt.to(s, problem != null ? "&c" + problem : "New token for " + a[1] + " is active. Read it in plugins/Votifier/config.yml, under tokens. It is not shown here on purpose.");
                }
                default -> Txt.to(s, "votes status | history [name] | pending | retry | reload | token <service>");
            }
        } catch (SQLException | IOException e) { getLogger().log(Level.WARNING, "votes " + sub + " failed", e); }
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        return cmd.getName().equals("votes") && console(s) && a.length == 1 ? List.of("status", "history", "pending", "retry", "reload", "token") : List.of();
    }

    String reload() {
        try { load(); return "Reloaded: " + Txt.plural(settings.sites().size(), "site") + "."; }
        catch (IOException | InvalidConfigurationException | IllegalArgumentException e) { return "&cNothing changed, config.yml has a problem: " + e.getMessage(); }
    }

    private void show(CommandSender s, List<Votes.Entry> l) {
        if (l.isEmpty()) Txt.to(s, "Nothing to show.");
        for (Votes.Entry e : l) Txt.to(s, "#" + e.id() + " " + Txt.when(e.received()) + " &f" + printable(e.name()) + "&7 " + printable(e.service()) + " &f" + e.state() + "&7 " + e.detail());
    }

    // ------------------------------------------------------------------ Owner figures

    List<String> stats() throws SQLException {
        long now = System.currentTimeMillis(), day = Votes.dayStart(now), week = Votes.weekStart(now, 0), month = Votes.monthStart(now);
        String since = "received >= ? AND " + Votes.VALID;
        List<String> l = new ArrayList<>();
        l.add("&7Votes today: &f" + votes.count(since, day) + " &7week: &f" + votes.count(since, week) + " &7month: &f" + votes.count(since, month) + " &7all: &f" + votes.count(Votes.VALID));
        l.add("&7Different voters this month: &f" + votes.voters(month));
        l.add("&7Keys paid this week: &f" + votes.count("state = 'GRANTED' AND settled >= ?", week) + " &7all: &f" + votes.count("state = 'GRANTED'"));
        l.add("&7Waiting for a reward: &f" + votes.count("state = 'PENDING'") + " &7failed: &f" + votes.count("state = 'FAILED'"));
        l.add("&7Streak rewards earned: &f" + streaks().earned() + " &7claimed: &f" + streaks().claimed(Streaks.Part.TRIM) + " templates, " + streaks().claimed(Streaks.Part.MATERIAL) + " materials");
        l.add("&7Refused, 30 days: duplicate &f" + votes.count("state = 'DUPLICATE'") + "&7, unknown &f" + votes.count("state = 'UNKNOWN'") + "&7, bad name &f" + votes.count("state = 'INVALID'"));
        for (Site s : settings.sites()) l.add("&7" + s.name() + " this month: &f" + votes.count("site = ? AND " + since, s.id(), month) + "&7, last: &f" + Txt.when(votes.last(s)));
        return l;
    }

    /** Every link of the chain, checked now. The answer comes back on the main thread. */
    void diagnose(Consumer<List<String>> done) {
        List<String> l = new ArrayList<>();
        var nv = Votifier.plugin();
        l.add(line(nv == null ? "NuVotifier is not running." : null, "NuVotifier " + (nv == null ? "" : nv.getPluginMeta().getVersion()) + " is running"));
        l.add(line(links.keyProblem(), "CCCrates accepts vote keys"));
        l.add(line(links.loginProblem(), "Logins are checked by CCSMPControl"));
        l.add(publicAddress.isBlank() ? "&eNo public address noted in config.yml" : "&7Address for server lists: &f" + publicAddress);
        Votifier.Net n = Votifier.net();
        if (n == null) { done.accept(l); return; }
        l.add(n.v1() ? "&eThe old v1 protocol is on. No site here needs it" : "&aOnly signed v2 votes are accepted");
        l.add(Votifier.lastRefused() == null ? "&aNo delivery was refused since the start" : "&eLast refused delivery: &f" + Votifier.lastRefused());
        if (n.port() == Votifier.UNCHANGED_PORT) l.add("&eStill on NuVotifier's standard port, not one given by the host");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            String p = Votifier.probe(n);
            l.add(line(p, "NuVotifier answers on port " + n.port() + " inside the server"));
            l.add("&8Only a test vote from a website proves it from outside.");
            if (isEnabled()) Bukkit.getScheduler().runTask(this, () -> done.accept(l));
        });
    }
    private static String line(String problem, String good) { return problem == null ? "&a" + good : "&c" + problem; }
}
