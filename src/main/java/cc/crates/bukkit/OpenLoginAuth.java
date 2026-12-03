package cc.crates.bukkit;

import java.lang.reflect.Method;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * plsjstlogin (OpeNLogin style) adapter, resolved reflectively so CCCrates has no compile or load-time dependency:
 * {@code plugin.getLoginManagement().isAuthenticated(String name)}. Any missing class/method, exception or disabled
 * plugin yields "not authenticated".
 */
public final class OpenLoginAuth implements AuthAdapter {
    private final String pluginName;
    private volatile String lastProblem = "not yet used";

    public OpenLoginAuth(String pluginName) {
        this.pluginName = pluginName;
    }

    @Override
    public boolean isAuthenticated(Player player) {
        try {
            Plugin p = Bukkit.getPluginManager().getPlugin(pluginName);
            if (p == null || !p.isEnabled()) {
                lastProblem = "auth plugin '" + pluginName + "' missing or disabled";
                return false;
            }
            Method getMgmt = p.getClass().getMethod("getLoginManagement");
            getMgmt.setAccessible(true);
            Object mgmt = getMgmt.invoke(p);
            if (mgmt == null) {
                lastProblem = "login management unavailable";
                return false;
            }
            Method is = mgmt.getClass().getMethod("isAuthenticated", String.class);
            is.setAccessible(true);
            Object r = is.invoke(mgmt, player.getName());
            lastProblem = "ok";
            return r instanceof Boolean b && b;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            lastProblem = "auth API mismatch: " + e.getClass().getSimpleName();
            return false;
        }
    }

    @Override
    public String describe() {
        return "OPENLOGIN(" + pluginName + ") last=" + lastProblem;
    }
}
