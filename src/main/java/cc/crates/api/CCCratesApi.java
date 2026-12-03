package cc.crates.api;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.bukkit.plugin.Plugin;

/**
 * Versioned public API (CCIS v1). Obtain with
 * {@code Bukkit.getServicesManager().load(CCCratesApi.class)} after declaring {@code softdepend: [CCCrates]}.
 * <p>Requirements: API version 1; producers must be listed and enabled in CCCrates' {@code config.yml}
 * ({@code producers.<PluginName>}); installing a plugin never unlocks anything by itself.
 * There is intentionally no redemption, item-delivery or arbitrary-command method.
 */
public interface CCCratesApi {
    int API_VERSION = 1;

    int apiVersion();

    /**
     * Register a producer. {@code producerApiVersion} is the CCCrates API version the producer was written for;
     * {@code health} is polled on every grant and must return false while the producer cannot vouch for its events.
     */
    ProducerRegistration registerProducer(Plugin producer, int producerApiVersion, BooleanSupplier health);

    /** Read-only balance of an account in one realm. Unknown crate or realm mismatch yields 0. */
    CompletableFuture<Integer> balance(UUID account, RewardRealm realm, String crateId);

    /** Read-only list of defined crate ids for a realm (definition existence, not enablement). */
    Set<String> crateIds(RewardRealm realm);

    /** Whether the realm is currently enabled AND fully verified for reward actions. */
    boolean isRealmActive(RewardRealm realm);
}
