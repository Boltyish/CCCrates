package cc.crates.bukkit;

import cc.crates.api.RewardRealm;
import cc.crates.realm.RealmGate;
import cc.crates.realm.RealmGate.Binding;
import cc.crates.realm.RealmGate.Context;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Settings;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Builds the realm gate from VERIFIED facts only: configured world name + uuid must match a loaded world, the world
 * must not be a guarded world, and the realm's configured inventory group must equal the group MyWorlds reports for
 * that world. Anything unverifiable leaves the realm without bound worlds (locked). Per-player facts (authentication,
 * transition, current group) are re-read on every call.
 */
public final class RealmService {
    private final Supplier<Settings> settings;
    private final AuthAdapter auth;
    private final GroupAdapter groups;
    private final TransitionTracker transitions;
    private final Logger log;
    private volatile RealmGate gate = new RealmGate(Map.of(), Set.of(), Set.of());
    private volatile List<String> diagnostics = List.of();

    public RealmService(Supplier<Settings> settings, AuthAdapter auth, GroupAdapter groups, TransitionTracker transitions, Logger log) {
        this.settings = settings;
        this.auth = auth;
        this.groups = groups;
        this.transitions = transitions;
        this.log = log;
    }

    public TransitionTracker transitions() {
        return transitions;
    }

    public AuthAdapter auth() {
        return auth;
    }

    public GroupAdapter groups() {
        return groups;
    }

    /** Rebuild the gate (enable, reload, world load/unload). Main thread. */
    public synchronized void rebuild() {
        Settings s = settings.get();
        List<String> diag = new ArrayList<>();
        Set<UUID> guarded = new HashSet<>();
        Set<String> guardedNames = new HashSet<>(s.guardedWorlds());
        for (String name : s.guardedWorlds()) {
            World w = Bukkit.getWorld(name);
            if (w != null) {
                guarded.add(w.getUID());
            }
        }
        Map<UUID, Binding> bound = new HashMap<>();
        Set<RewardRealm> enabled = EnumSet.noneOf(RewardRealm.class);
        for (RewardRealm realm : RewardRealm.values()) {
            Settings.RealmSettings rs = s.realm(realm);
            if (!rs.enabled()) {
                diag.add(realm + ": disabled");
                continue;
            }
            if (rs.inventoryGroup().isBlank()) {
                diag.add(realm + ": inventory-group not configured -> locked");
                continue;
            }
            int verified = 0;
            for (Settings.WorldRef ref : rs.worlds()) {
                if (guardedNames.contains(ref.name())) {
                    diag.add(realm + ": world '" + ref.name() + "' is a guarded world -> refused");
                    continue;
                }
                World w = Bukkit.getWorld(ref.name());
                if (w == null) {
                    diag.add(realm + ": world '" + ref.name() + "' is not loaded");
                    continue;
                }
                if (ref.uuid() == null) {
                    diag.add(realm + ": world '" + ref.name() + "' has no verified uuid (actual " + w.getUID() + ") -> locked");
                    continue;
                }
                if (!ref.uuid().equals(w.getUID())) {
                    diag.add(realm + ": world '" + ref.name() + "' uuid mismatch -> locked");
                    continue;
                }
                Optional<String> g = groups.groupOf(ref.name());
                if (g.isEmpty() || !g.get().equals(rs.inventoryGroup())) {
                    diag.add(realm + ": world '" + ref.name() + "' MyWorlds group is '" + g.orElse("unknown")
                            + "', expected '" + rs.inventoryGroup() + "' -> locked");
                    continue;
                }
                bound.put(w.getUID(), new Binding(realm, rs.inventoryGroup()));
                verified++;
            }
            if (verified > 0) {
                enabled.add(realm);
            }
            diag.add(realm + ": " + verified + "/" + rs.worlds().size() + " worlds verified");
        }
        try {
            gate = new RealmGate(bound, enabled, guarded);
        } catch (IllegalArgumentException e) {
            diag.add("GATE REFUSED: " + e.getMessage() + " -> all realms locked");
            gate = new RealmGate(Map.of(), Set.of(), Set.of());
        }
        diagnostics = List.copyOf(diag);
        for (String d : diag) {
            if (d.contains("locked") || d.contains("refused") || d.contains("REFUSED")) {
                log.warning("[realm] " + d);
            }
        }
    }

    public RealmGate gate() {
        return gate;
    }

    public List<String> diagnostics() {
        return diagnostics;
    }

    /** Fresh per-player facts. Never cached: revalidate on every click, selection and delivery. */
    public Context contextOf(Player p) {
        World w = p.getWorld();
        boolean online = p.isOnline() && !p.isDead();
        GameMode gm = p.getGameMode();
        boolean eligible = online && (gm == GameMode.SURVIVAL || gm == GameMode.ADVENTURE);
        boolean authenticated = online && auth.isAuthenticated(p);
        String group = groups.groupOf(w.getName()).orElse(null);
        return new Context(authenticated ? p.getUniqueId() : null, w.getUID(), group, authenticated,
                online && transitions.isSettled(p), eligible);
    }

    /**
     * Why this player currently has no realm scope (player hint and console diagnostics); empty when every fact checks out.
     * Re-reads the same per-player facts as {@link #contextOf}, so the two cannot disagree for long.
     */
    public Optional<String> denialReason(Player p) {
        if (p == null || !p.isOnline() || p.isDead()) {
            return Optional.of("you must be online and alive");
        }
        if (!auth.isAuthenticated(p)) {
            return Optional.of(auth.healthy() ? "you have not logged in yet" : "the login check is unavailable, please tell staff");
        }
        GameMode gm = p.getGameMode();
        if (gm != GameMode.SURVIVAL && gm != GameMode.ADVENTURE) {
            return Optional.of("switch to survival or adventure mode");
        }
        World w = p.getWorld();
        Optional<Binding> b = gate.binding(w.getUID());
        if (b.isEmpty()) {
            return Optional.of("world '" + w.getName() + "' is not a crate world");
        }
        if (!gate.isRealmEnabled(b.get().realm())) {
            return Optional.of(b.get().realm() + " crates are locked");
        }
        String group = groups.groupOf(w.getName()).orElse(null);
        if (!b.get().inventoryGroup().equals(group)) {
            return Optional.of("inventory group '" + (group == null ? "unknown" : group) + "' does not match '"
                    + b.get().inventoryGroup() + "'");
        }
        if (!transitions.isSettled(p)) {
            return Optional.of("your inventory is still switching, try again in a moment");
        }
        return Optional.empty();
    }

    public Optional<Scope> scopeOf(Player p) {
        if (p == null) {
            return Optional.empty();
        }
        return gate.scope(contextOf(p));
    }

    public boolean mayRedeem(Player p, Scope intended) {
        return p != null && gate.mayRedeem(contextOf(p), intended);
    }

    /** Authenticated and verified account id regardless of world (used only for read-only displays and name registry). */
    public Optional<UUID> verifiedAccount(Player p) {
        return p.isOnline() && auth.isAuthenticated(p) ? Optional.of(p.getUniqueId()) : Optional.empty();
    }
}
