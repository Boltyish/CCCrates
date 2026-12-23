package net.ccsmp.control.api;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * View of the temporary Survival End lockdown, registered in Bukkit's ServicesManager by CCSMPControl 2.1.0+.
 * CCEndgame reads this instead of keeping a second, competing gate. Opening the End stays audited: {@code /ccsmp endlock off}, or
 * {@link #openAfterVictory} once, for the community's genuine first victory. Nothing here can close or re-seal the End.
 */
public interface SurvivalEndAccess {
    /** API version of this interface. */
    int VERSION = 2;

    /** True while Survival's End is closed to ordinary players. */
    boolean locked();

    /** The exact name of the locked world (Survival's End), e.g. {@code world_the_end}. */
    String endWorld();

    /** Whether this player may enter Survival's End right now (false for everyone except an Owner on an active, audited visit). */
    boolean mayEnter(Player player);

    /** Verified, authenticated Owner who is also a console-bound End holder. Never true for OP, a permission node or a matching name. (v2) */
    boolean verifiedHolder(Player player);

    /** Whether this player has logged in with the server's login plugin (false when that cannot be proven). (v2) */
    boolean authenticated(Player player);

    /** Seconds left of an existing Survival PvP combat or Trial Engagement, 0 when free. An encounter must refuse a player who is not free. (v2) */
    int engagedSeconds(Player player);

    /** A safety teleport that the combat travel rules never refuse, for evacuating an arena. (v2) */
    boolean safetyTeleport(Player player, Location to);

    /**
     * Opens Survival's End for everyone after a genuine official victory. Audited like {@code endlock off}. Only the plugin named in
     * {@link EndgamePolicy#PLUGIN} with a live policy registration may call it. Returns null on success, otherwise the reason. (v2)
     */
    String openAfterVictory(Plugin caller, String record);
}
