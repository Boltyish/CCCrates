package cc.crates.realm;

import cc.crates.api.RewardRealm;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure realm eligibility policy (adapted from the V4 scaffold). Bukkit/MyWorlds/auth adapters must provide
 * VERIFIED facts; this class only decides. A pure policy check is not by itself verified world isolation.
 */
public final class RealmGate {
    public record Binding(RewardRealm realm, String inventoryGroup) {
        public Binding {
            Objects.requireNonNull(realm);
            if (inventoryGroup == null || inventoryGroup.isBlank()) {
                throw new IllegalArgumentException("Missing inventory group");
            }
        }
    }

    public record Context(UUID authenticatedAccount, UUID world, String verifiedInventoryGroup,
                          boolean authenticated, boolean transitionComplete, boolean eligibleForRewards) {
    }

    public record Scope(UUID account, RewardRealm realm) {
        public Scope {
            Objects.requireNonNull(account);
            Objects.requireNonNull(realm);
        }
    }

    private final Map<UUID, Binding> worlds;
    private final Set<RewardRealm> enabled;

    public RealmGate(Map<UUID, Binding> worlds, Set<RewardRealm> enabled, Set<UUID> guardedWorlds) {
        this.worlds = Map.copyOf(worlds);
        this.enabled = Set.copyOf(enabled);
        Map<String, RewardRealm> groups = new HashMap<>();
        for (Map.Entry<UUID, Binding> e : this.worlds.entrySet()) {
            if (guardedWorlds.contains(e.getKey())) {
                throw new IllegalArgumentException("Guarded world cannot be a reward world");
            }
            Binding b = e.getValue();
            RewardRealm prior = groups.putIfAbsent(b.inventoryGroup(), b.realm());
            if (prior != null && prior != b.realm()) {
                throw new IllegalArgumentException("Shared inventory group across reward realms");
            }
        }
    }

    public Optional<Scope> scope(Context c) {
        if (c == null || c.authenticatedAccount() == null || c.world() == null || !c.authenticated()
                || !c.transitionComplete() || !c.eligibleForRewards()) {
            return Optional.empty();
        }
        Binding b = worlds.get(c.world());
        if (b == null || !enabled.contains(b.realm()) || !b.inventoryGroup().equals(c.verifiedInventoryGroup())) {
            return Optional.empty();
        }
        return Optional.of(new Scope(c.authenticatedAccount(), b.realm()));
    }

    public boolean mayRedeem(Context current, Scope intended) {
        return intended != null && scope(current).filter(intended::equals).isPresent();
    }

    public boolean isBoundWorld(UUID world) {
        return world != null && worlds.containsKey(world);
    }

    public Optional<Binding> binding(UUID world) {
        return Optional.ofNullable(worlds.get(world));
    }

    public boolean isRealmEnabled(RewardRealm realm) {
        return enabled.contains(realm);
    }

    /** True when at least one world is bound for the realm AND the realm is enabled. */
    public boolean isRealmActive(RewardRealm realm) {
        return enabled.contains(realm) && worlds.values().stream().anyMatch(b -> b.realm() == realm);
    }

    public Set<UUID> boundWorlds() {
        return worlds.keySet();
    }
}
