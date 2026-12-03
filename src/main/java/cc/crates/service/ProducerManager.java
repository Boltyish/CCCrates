package cc.crates.service;

import cc.crates.api.CCCratesApi;
import cc.crates.api.GrantRequest;
import cc.crates.api.GrantResult;
import cc.crates.api.ProducerHandle;
import cc.crates.api.ProducerRegistration;
import cc.crates.api.RewardRealm;
import cc.crates.catalog.CrateDefinition;
import cc.crates.realm.RealmGate;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;

/**
 * Implements the public API and gates every external grant: registration, version compatibility, health, configured
 * realm, explicit crate/source enablement and (for seasonal crates) the owner-configured event window must ALL pass.
 * A plugin merely being installed unlocks nothing.
 */
public final class ProducerManager implements CCCratesApi {
    private final CrateService service;
    private final Supplier<Settings> settings;
    private final Supplier<RealmGate> gate;
    private final Clock clock;
    private final Map<String, Handle> handles = new ConcurrentHashMap<>();
    private volatile boolean shutdown;

    public ProducerManager(CrateService service, Supplier<Settings> settings, Supplier<RealmGate> gate, Clock clock) {
        this.service = service;
        this.settings = settings;
        this.gate = gate;
        this.clock = clock;
    }

    @Override
    public int apiVersion() {
        return API_VERSION;
    }

    @Override
    public ProducerRegistration registerProducer(Plugin producer, int producerApiVersion, BooleanSupplier health) {
        return register(producer.getName(), producerApiVersion, health);
    }

    /** Name-based registration (the Plugin overload derives the name from the plugin itself). */
    public ProducerRegistration register(String name, int producerApiVersion, BooleanSupplier health) {
        if (shutdown) {
            return new ProducerRegistration(ProducerRegistration.Status.UNAVAILABLE, null, "CCCrates is shutting down");
        }
        Settings.ProducerSettings ps = settings.get().producer(name).orElse(null);
        if (ps == null) {
            return new ProducerRegistration(ProducerRegistration.Status.NOT_CONFIGURED, null,
                    "No producers." + name + " entry in CCCrates config.yml");
        }
        if (!ps.enabled()) {
            return new ProducerRegistration(ProducerRegistration.Status.DISABLED, null, "Producer is not enabled by the owner");
        }
        if (producerApiVersion != API_VERSION || producerApiVersion < ps.minApiVersion()) {
            return new ProducerRegistration(ProducerRegistration.Status.INCOMPATIBLE_VERSION, null,
                    "CCCrates API v" + API_VERSION + " required, producer declares v" + producerApiVersion);
        }
        Handle h = new Handle(name, health == null ? () -> true : health);
        Handle old = handles.put(name, h);
        if (old != null) {
            old.active = false;
        }
        return new ProducerRegistration(ProducerRegistration.Status.OK, h, "Registered");
    }

    @Override
    public CompletableFuture<Integer> balance(UUID account, RewardRealm realm, String crateId) {
        if (shutdown || account == null || realm == null || crateId == null) {
            return CompletableFuture.completedFuture(0);
        }
        return service.balance(account, realm, crateId);
    }

    @Override
    public Set<String> crateIds(RewardRealm realm) {
        Set<String> out = new TreeSet<>();
        for (CrateDefinition d : service.catalog().forRealm(realm)) {
            out.add(d.id());
        }
        return out;
    }

    @Override
    public boolean isRealmActive(RewardRealm realm) {
        return !shutdown && gate.get().isRealmActive(realm);
    }

    public Set<String> registeredProducers() {
        Set<String> out = new TreeSet<>();
        for (Handle h : handles.values()) {
            if (h.active) {
                out.add(h.name);
            }
        }
        return out;
    }

    public void shutdown() {
        shutdown = true;
        for (Handle h : handles.values()) {
            h.active = false;
        }
        handles.clear();
    }

    // ------------------------------------------------------------------ internal / admin sources

    /** Internal challenge tracker grant: same crate-level gates, producer "internal", deterministic source ids. */
    public CompletableFuture<GrantResult> internalGrant(UUID account, RewardRealm realm, String crateId, String sourceEventId) {
        if (shutdown) {
            return CompletableFuture.completedFuture(GrantResult.unavailable("shutting down"));
        }
        CrateDefinition d = service.catalog().get(crateId);
        if (d == null || d.realm() != realm) {
            return CompletableFuture.completedFuture(GrantResult.denied("Unknown crate"));
        }
        if (!d.internalSource()) {
            return CompletableFuture.completedFuture(GrantResult.denied("Crate has an external key source"));
        }
        GrantResult gateResult = checkCrateGates(d, null);
        if (gateResult != null) {
            return CompletableFuture.completedFuture(gateResult);
        }
        return service.grant(new CrateService.InternalGrant(account, realm, crateId, 1, "internal", sourceEventId, null,
                null, true, CrateService.KIND_GRANT));
    }

    /** Gate check for challenge redemption: empty when an internal grant of this crate is currently allowed. */
    public java.util.Optional<GrantResult> internalGateFailure(RewardRealm realm, String crateId) {
        if (shutdown) {
            return java.util.Optional.of(GrantResult.unavailable("shutting down"));
        }
        CrateDefinition d = service.catalog().get(crateId);
        if (d == null || d.realm() != realm || !d.internalSource()) {
            return java.util.Optional.of(GrantResult.denied("Crate is not an internal challenge source"));
        }
        return java.util.Optional.ofNullable(checkCrateGates(d, null));
    }

    /** Owner grant: audited, caps enforced unless explicitly overridden AND the config permits overrides. */
    public CompletableFuture<GrantResult> adminGrant(String actor, UUID account, RewardRealm realm, String crateId, int count,
                                                     String scopeId, boolean overrideCaps) {
        CrateDefinition d = service.catalog().get(crateId);
        if (d == null || d.realm() != realm) {
            return CompletableFuture.completedFuture(GrantResult.denied("Unknown crate for realm"));
        }
        // owner grants obey the same gates as every other source: realm, crate, key source and (seasonal) event window
        GrantResult gate = checkCrateGates(d, scopeId);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        if (overrideCaps && !settings.get().caps().allowAdminOverride()) {
            return CompletableFuture.completedFuture(GrantResult.denied("Cap override is disabled in config (caps.allow-admin-override)"));
        }
        return service.grant(new CrateService.InternalGrant(account, realm, crateId, count, "admin",
                UUID.randomUUID().toString(), scopeId, actor, !overrideCaps, CrateService.KIND_ADMIN_GRANT));
    }

    // ------------------------------------------------------------------ gating

    /** @return null when all crate-level gates pass, else the refusing result */
    private GrantResult checkCrateGates(CrateDefinition d, String scopeId) {
        Settings s = settings.get();
        if (!s.realm(d.realm()).enabled()) {
            return GrantResult.unavailable("Realm " + d.realm().id() + " is not enabled");
        }
        if (!service.crateEnabled(d)) {
            return GrantResult.unavailable("Crate " + d.id() + " is not enabled");
        }
        if (!service.keySourceEnabled(d)) {
            return GrantResult.unavailable("Key source for " + d.id() + " is not enabled");
        }
        if (d.seasonal()) {
            Settings.EventWindow w = scopeId == null ? null : s.event(scopeId).orElse(null);
            if (w == null || !w.contains(clock.instant())) {
                return GrantResult.unavailable("No active configured event window for scope " + scopeId);
            }
        }
        return null;
    }

    private final class Handle implements ProducerHandle {
        private final String name;
        private final BooleanSupplier health;
        private volatile boolean active = true;

        Handle(String name, BooleanSupplier health) {
            this.name = name;
            this.health = health;
        }

        @Override
        public String producerName() {
            return name;
        }

        @Override
        public boolean isActive() {
            return active && !shutdown;
        }

        @Override
        public CompletableFuture<GrantResult> grantKey(GrantRequest r) {
            return CompletableFuture.completedFuture(precheck(r)).thenCompose(pre -> pre != null
                    ? CompletableFuture.completedFuture(pre)
                    : service.grant(new CrateService.InternalGrant(r.account(), r.realm(), r.crateId(), r.count(), name,
                    r.sourceEventId(), r.scopeId(), null, true, CrateService.KIND_GRANT)));
        }

        private GrantResult precheck(GrantRequest r) {
            if (!isActive()) {
                return GrantResult.unavailable("Producer registration is no longer active");
            }
            Settings.ProducerSettings ps = settings.get().producer(name).orElse(null);
            if (ps == null || !ps.enabled()) {
                return GrantResult.unavailable("Producer is disabled");
            }
            boolean healthy;
            try {
                healthy = health.getAsBoolean();
            } catch (RuntimeException e) {
                healthy = false;
            }
            if (!healthy) {
                return GrantResult.unavailable("Producer reports unhealthy");
            }
            if (!ps.realms().contains(r.realm())) {
                return GrantResult.denied("Producer is not permitted for realm " + r.realm().id());
            }
            if (!ps.allowsCrate(r.crateId())) {
                return GrantResult.denied("Producer is not permitted for crate " + r.crateId());
            }
            CrateDefinition d = service.catalog().get(r.crateId());
            if (d == null || d.realm() != r.realm()) {
                return GrantResult.denied("Unknown crate for realm");
            }
            if (d.internalSource()) {
                return GrantResult.denied("Crate " + d.id() + " is earned through CCCrates' own challenges");
            }
            return checkCrateGates(d, r.scopeId());
        }

        @Override
        public void close() {
            active = false;
            handles.remove(name, this);
        }
    }
}
