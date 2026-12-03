package cc.crates.bukkit;

import org.bukkit.entity.Player;

/** Source of truth for "this player has authenticated". Fail closed on any doubt. */
public interface AuthAdapter {
    boolean isAuthenticated(Player player);

    String describe();

    /** Resolve the underlying API now (enable, reload) and return a one-line report. Never throws. */
    default String probe() {
        return describe();
    }

    /** False when the login check itself is unavailable (plugin missing, API not found, call failing), as opposed to "not logged in". */
    default boolean healthy() {
        return true;
    }
}
