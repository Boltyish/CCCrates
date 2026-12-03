package cc.crates.api;

import java.util.concurrent.CompletableFuture;

/**
 * Capability returned to a registered producer plugin. The producer identity is fixed at registration from the
 * plugin's own name and cannot be supplied per call. Every call re-checks configuration, health, realm, feature
 * enablement, caps and event windows; a handle outliving CCCrates returns UNAVAILABLE rather than failing.
 */
public interface ProducerHandle {
    String producerName();

    boolean isActive();

    /** Credit a realm-bound virtual key entitlement. Safe to retry with the same sourceEventId. Complete on any thread; never call Bukkit API from the completion callback without rescheduling. */
    CompletableFuture<GrantResult> grantKey(GrantRequest request);

    default CompletableFuture<GrantResult> grantKey(java.util.UUID account, RewardRealm realm, String crateId, int count, String sourceEventId) {
        return grantKey(GrantRequest.of(account, realm, crateId, count, sourceEventId));
    }

    /** Release the registration (call from the producer's onDisable). */
    void close();
}
