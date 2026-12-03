package cc.crates.bukkit;

import org.bukkit.entity.Player;

/** Nobody is ever authenticated: every reward action stays locked. */
public final class NoAuth implements AuthAdapter {
    @Override
    public boolean isAuthenticated(Player player) {
        return false;
    }

    @Override
    public String describe() {
        return "NONE (everything locked)";
    }

    @Override
    public boolean healthy() {
        return false;
    }
}
