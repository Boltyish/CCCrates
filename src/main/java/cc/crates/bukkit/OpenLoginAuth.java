package cc.crates.bukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Login-plugin adapter (plsjstlogin / OpeNLogin style). The plugin is found by normalised name among the loaded plugins
 * (case, spaces and punctuation ignored), and its "is logged in" API is discovered reflectively by {@link LoginApi}
 * instead of being assumed. A missing plugin, an undiscoverable API or a failing call yields "not authenticated" and a
 * visible problem report (see {@link #describe()}); it never grants access.
 */
public final class OpenLoginAuth implements AuthAdapter {
    private static final List<String> ALSO_TRY = List.of("PlsJustLogin", "PlsJstLogin", "OpenLogin", "OpeNLogin");
    private static final long RETRY_MS = 5_000L;

    private final String configuredName;
    private final Supplier<Plugin[]> plugins;
    private final LongSupplier millis;
    private final Logger log;
    private Plugin bound;
    private LoginApi api;
    private long nextDiscovery;
    private volatile String problem = "not yet used";
    private volatile boolean ok;

    public OpenLoginAuth(String pluginName, Logger log) {
        this(pluginName, () -> Bukkit.getPluginManager().getPlugins(), System::currentTimeMillis, log);
    }

    OpenLoginAuth(String pluginName, Supplier<Plugin[]> plugins, LongSupplier millis, Logger log) {
        this.configuredName = pluginName;
        this.plugins = plugins;
        this.millis = millis;
        this.log = log;
    }

    @Override
    public boolean isAuthenticated(Player player) {
        LoginApi a = resolve();
        if (a == null) {
            return false;
        }
        try {
            boolean r = a.isAuthenticated(player);
            report("ok", true);
            return r;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Throwable t = e.getCause() != null ? e.getCause() : e;
            report("login call failed: " + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()), false);
            return false;
        }
    }

    @Override
    public String probe() {
        resolve();
        return describe();
    }

    @Override
    public boolean healthy() {
        resolve();
        return ok;
    }

    @Override
    public String describe() {
        LoginApi a;
        synchronized (this) {
            a = api;
        }
        return "OPENLOGIN(" + configuredName + ") " + (a != null ? a.describe() : "unresolved") + " last=" + problem;
    }

    /** The bound API, discovering it when the plugin is new or the previous attempt failed more than RETRY_MS ago. */
    private synchronized LoginApi resolve() {
        Plugin p = findPlugin();
        if (p == null || !p.isEnabled()) {
            api = null;
            bound = null;
            report("auth plugin '" + configuredName + "' missing or disabled", false);
            return null;
        }
        if (api != null && p == bound) {
            return api;
        }
        long now = millis.getAsLong();
        if (p == bound && now < nextDiscovery) {
            return null;
        }
        bound = p;
        LoginApi.Discovery d = LoginApi.discover(p);
        if (d.api() != null) {
            api = d.api();
            report("ok", true);
            log.info("[auth] bound to " + p.getName() + ": " + api.describe());
        } else {
            api = null;
            nextDiscovery = now + RETRY_MS;
            report(d.problem(), false);
            log.warning("[auth] could not bind to " + p.getName() + ": " + d.problem());
        }
        return api;
    }

    private void report(String text, boolean healthy) {
        problem = text;
        ok = healthy;
    }

    private Plugin findPlugin() {
        List<String> wanted = new ArrayList<>();
        wanted.add(norm(configuredName));
        for (String n : ALSO_TRY) {
            wanted.add(norm(n));
        }
        Plugin[] all = plugins.get();
        for (String w : wanted) {
            for (Plugin p : all) {
                if (norm(p.getName()).equals(w)) {
                    return p;
                }
            }
        }
        return null;
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
