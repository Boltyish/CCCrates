package cc.votes;

import cc.crates.api.CCCratesApi;
import cc.crates.api.GrantRequest;
import cc.crates.api.GrantResult;
import cc.crates.api.ProducerHandle;
import cc.crates.api.ProducerRegistration;
import cc.crates.api.RewardRealm;
import net.ccsmp.control.api.SurvivalEndAccess;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The other plugins. Each call survives the other plugin being absent, old or broken, and says so in plain words. */
final class Links {
    static final String CRATE = "vote";
    private final CCVotes pl;
    private volatile ProducerHandle keys;
    private volatile String keyProblem = "not connected yet";

    Links(CCVotes pl) { this.pl = pl; }

    private static Plugin plugin(String n) { Plugin p = Bukkit.getPluginManager().getPlugin(n); return p != null && p.isEnabled() ? p : null; }
    static String cut(Throwable t) { return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()); }

    // ------------------------------------------------------------------ CCSMPControl: who has logged in, who is an Owner

    private SurvivalEndAccess control() {
        try {
            SurvivalEndAccess a = Bukkit.getServicesManager().load(SurvivalEndAccess.class);
            return a != null && SurvivalEndAccess.class.getField("VERSION").getInt(null) >= 2 ? a : null;
        } catch (Throwable t) { return null; }
    }

    String loginProblem() { return control() == null ? "CCSMPControl 2.2.0 or newer is not running, so logins cannot be proven. Votes wait." : null; }
    /** Unknown counts as not logged in. */
    boolean authenticated(Player p) { try { SurvivalEndAccess a = control(); return a != null && a.authenticated(p); } catch (Throwable t) { return false; } }
    /** Pinned UUID, bound from the console and logged in. Never a name, OP or a permission. */
    boolean owner(Player p) { try { SurvivalEndAccess a = control(); return a != null && a.verifiedHolder(p); } catch (Throwable t) { return false; } }

    // ------------------------------------------------------------------ CCCrates

    private static CCCratesApi crates() { return plugin("CCCrates") == null ? null : Bukkit.getServicesManager().load(CCCratesApi.class); }

    /** Null when keys can be granted. */
    String keyProblem() { connect(); return keys != null && keys.isActive() ? null : keyProblem; }

    private synchronized void connect() {
        try {
            if (keys != null && keys.isActive()) return;
            keys = null;
            CCCratesApi api = crates();
            if (api == null) { keyProblem = "CCCrates is not running. Vote rewards wait."; return; }
            ProducerRegistration r = api.registerProducer(pl, CCCratesApi.API_VERSION, pl::isEnabled);
            if (r.ok()) { keys = r.handle(); keyProblem = null; }
            else keyProblem = "CCCrates does not accept vote keys (" + r.status() + (r.detail() == null || r.detail().isEmpty() ? "" : ", " + r.detail()) + ").";
        } catch (Throwable t) { keys = null; keyProblem = "CCCrates could not be used (" + cut(t) + ")."; }
    }

    CompletableFuture<GrantResult> grant(UUID account, String source) {
        connect();
        ProducerHandle k = keys;
        return k == null ? CompletableFuture.completedFuture(GrantResult.unavailable(keyProblem)) : k.grantKey(GrantRequest.of(account, RewardRealm.SURVIVAL, CRATE, 1, source));
    }

    /** Unused Vote Crate Keys, -1 when CCCrates cannot say. */
    CompletableFuture<Integer> balance(UUID account) {
        try {
            CCCratesApi api = crates();
            return api == null ? CompletableFuture.completedFuture(-1) : api.balance(account, RewardRealm.SURVIVAL, CRATE).exceptionally(t -> -1);
        } catch (Throwable t) { return CompletableFuture.completedFuture(-1); }
    }

    void close() { ProducerHandle k = keys; keys = null; try { if (k != null) k.close(); } catch (Throwable t) { /* CCCrates already gone */ } }
}
