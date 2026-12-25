package cc.votes;

import com.vexsoftware.votifier.model.Vote;
import com.vexsoftware.votifier.model.VotifierEvent;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Everything about NuVotifier. Tokens are only ever written here: they are never read back, logged, shown or stored by CCVotes. */
final class Votifier {
    static final int UNCHANGED_PORT = 8192;
    private static final Pattern SERVICE = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private Votifier() { }

    /** Its own class, so that CCVotes still starts when NuVotifier is missing. */
    static final class Receiver implements Listener {
        private final CCVotes pl;
        Receiver(CCVotes pl) { this.pl = pl; }
        @EventHandler public void vote(VotifierEvent e) { Vote v = e.getVote(); pl.receive(v.getServiceName(), v.getUsername(), v.getTimeStamp()); }
    }

    /** In plugins/Votifier/config.yml: a token with this value is replaced by a random one before NuVotifier starts. */
    static final String GENERATE = "GENERATE";
    private static final Pattern SPOKEN = Pattern.compile("(?i)(token is:? *)\\S+");

    /** Called while plugins load. Fills in new tokens silently and keeps NuVotifier from printing any. */
    static void prepare(java.util.logging.Logger log) {
        Plugin p = Bukkit.getPluginManager().getPlugin("Votifier");
        if (p == null) return;
        p.getLogger().setFilter(r -> {
            boolean refused = r.getMessage() != null && r.getMessage().startsWith(REFUSED);
            r.setMessage(redact(refused ? explain(r.getMessage(), r.getThrown()) : r.getMessage()));
            if (refused) r.setThrown(null);
            return true;
        });
        Path file = config(p).toPath();
        if (!Files.exists(file)) return;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            YamlConfiguration y = flat(text);
            var tokens = y.getConfigurationSection("tokens");
            if (tokens == null) return;
            String next = text;
            for (String s : tokens.getKeys(false)) if (GENERATE.equals(tokens.getString(s))) {
                next = withToken(next, s, random());
                if (next == null) { log.warning("The token for " + s + " in plugins/Votifier/config.yml could not be generated."); return; }
                log.info("Generated a private vote token for " + s + ". It is only in plugins/Votifier/config.yml.");
            }
            if (!next.equals(text)) write(file, next);
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException e) { log.warning("plugins/Votifier/config.yml could not be prepared: " + e.getClass().getSimpleName()); }
    }

    /** Voters' addresses stay out of the log, also with debug on. */
    private static final Pattern VOTER = Pattern.compile("(?i)(\\baddress: ?)[^\\s)]+");
    private static final String REFUSED = "Unable to process vote from";
    private static volatile String lastRefused;

    static String redact(String s) { return s == null ? null : VOTER.matcher(SPOKEN.matcher(s).replaceAll("$1[hidden]")).replaceAll("$1[hidden]"); }

    /** One line with the reason instead of a stack trace. NuVotifier only hands the reason over with debug: true. */
    static String explain(String message, Throwable t) {
        Throwable root = t;
        for (int i = 0; i < 10 && root != null && root.getCause() != null; i++) root = root.getCause();
        String why = root == null ? null : reason(root);
        lastRefused = Txt.when(System.currentTimeMillis()) + ": " + (why == null ? "no reason given (set debug: true in plugins/Votifier/config.yml)" : why);
        return why == null ? message : message + ": " + why;
    }
    private static String reason(Throwable t) {
        String m = String.valueOf(t.getMessage()), l = m.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("signature")) return "wrong token: the token in this website's form is not the one for its service name in plugins/Votifier/config.yml";
        if (l.contains("unknown service")) return "unknown service name (" + CCVotes.printable(m.length() > 80 ? m.substring(0, 80) : m) + "): give it a token with votes token <service> and list it under services in plugins/CCVotes/config.yml";
        if (l.contains("challenge")) return "wrong challenge: a replayed or badly timed delivery";
        if (l.contains("timestamp") || l.contains("missing")) return "incomplete vote";
        return "not a Votifier v2 vote, often just a port scanner (" + CCVotes.printable(t.getClass().getSimpleName() + ": " + (m.length() > 80 ? m.substring(0, 80) : m)) + ")";
    }
    /** The last delivery NuVotifier turned away since the start, or null. */
    static String lastRefused() { return lastRefused; }
    private static String random() { return new BigInteger(130, new SecureRandom()).toString(32); }
    private static void write(Path file, String text) throws IOException {
        Path tmp = file.resolveSibling("config.yml.new");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static Plugin plugin() { Plugin p = Bukkit.getPluginManager().getPlugin("Votifier"); return p != null && p.isEnabled() ? p : null; }
    private static File config(Plugin p) { return new File(p.getDataFolder(), "config.yml"); }

    record Net(String host, int port, boolean v1) { }

    /** Only the three network settings. */
    static Net net() {
        Plugin p = plugin();
        if (p == null) return null;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(config(p));
        return new Net(y.getString("host", "0.0.0.0"), y.getInt("port", UNCHANGED_PORT), !y.getBoolean("disable-v1-protocol"));
    }

    /** Connects like a server list would and waits for NuVotifier's greeting. Never call this on the main thread. Null when it answers. */
    static String probe(Net n) {
        String host = n.host().isBlank() || n.host().equals("0.0.0.0") ? "127.0.0.1" : n.host();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, n.port()), 3000);
            s.setSoTimeout(3000);
            InputStream in = s.getInputStream();
            String hello = new String(in.readNBytes(10), StandardCharsets.US_ASCII);
            return hello.equals("VOTIFIER 2") ? null : "Port " + n.port() + " is answered by something that is not NuVotifier.";
        } catch (IOException e) { return "Nothing answers on port " + n.port() + " inside the server (" + e.getClass().getSimpleName() + ")."; }
    }

    /**
     * Gives one service (or "default") a new random token in NuVotifier's config.yml. Only that line changes; the result is parsed and compared
     * before it replaces the file. No backup is made because it would keep the old secret. Returns a problem or null.
     */
    static String newToken(String service) throws IOException {
        Plugin p = plugin();
        if (p == null) return "NuVotifier is not running.";
        if (!SERVICE.matcher(service).matches()) return "That is not a possible service name.";
        Path file = config(p).toPath();
        String old = Files.readString(file, StandardCharsets.UTF_8), next = withToken(old, service, random());
        if (next == null) return "The tokens section of plugins/Votifier/config.yml was not recognised. Nothing was changed.";
        write(file, next);
        return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "votifier:nvreload") ? null : "The token was written, but NuVotifier did not reload. Restart the server.";
    }

    /** The config text with this token set, or null when the text is not what we expect or anything else would change. */
    static String withToken(String text, String service, String token) {
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        int head = -1, at = -1;
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).matches("tokens:\\s*(#.*)?")) { head = i; break; }
        if (head < 0) return null;
        String indent = "  ";
        for (int i = head + 1; i < lines.size(); i++) {
            String l = lines.get(i);
            if (l.isBlank() || l.stripLeading().startsWith("#")) continue;
            Matcher m = Pattern.compile("(\\s+)(['\"]?)([^:'\"]+)\\2:.*").matcher(l.stripTrailing());
            if (!m.matches()) break;               // the next section starts here
            indent = m.group(1);
            if (m.group(3).equals(service)) { at = i; break; }
        }
        String line = indent + "'" + service + "': '" + token + "'";
        if (at >= 0) lines.set(at, line); else lines.add(head + 1, line);
        String out = String.join("\n", lines);
        try {
            YamlConfiguration a = flat(text), b = flat(out);
            if (!token.equals(b.getString("tokens\u0000" + service))) return null;
            a.set("tokens\u0000" + service, token);
            return sameValues(a, b) ? out : null;
        } catch (org.bukkit.configuration.InvalidConfigurationException e) { return null; }
    }

    /** Service names may contain dots, so paths are separated by a character no name can contain. */
    private static YamlConfiguration flat(String s) throws org.bukkit.configuration.InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration(); y.options().pathSeparator('\u0000'); y.loadFromString(s); return y;
    }
    private static boolean sameValues(YamlConfiguration a, YamlConfiguration b) {
        if (!a.getKeys(true).equals(b.getKeys(true))) return false;
        for (String k : a.getKeys(true)) if (!a.isConfigurationSection(k) && !java.util.Objects.equals(a.get(k), b.get(k))) return false;
        return true;
    }
}
