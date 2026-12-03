package cc.crates.bukkit;

import org.bukkit.entity.Player;

/** Source of truth for "this player has authenticated". Fail closed on any doubt. */
public interface AuthAdapter {
    boolean isAuthenticated(Player player);

    String describe();
}
