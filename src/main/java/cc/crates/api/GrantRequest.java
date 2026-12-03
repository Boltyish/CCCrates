package cc.crates.api;

import java.util.Objects;
import java.util.UUID;

/**
 * Typed entitlement request. {@code account} must be a verified authenticated account id (never typed by a
 * player). {@code sourceEventId} must be unique per producer and stable across retries.
 * {@code scopeId} is the event id, season id or milestone id when the crate cap unit needs one.
 */
public record GrantRequest(UUID account, RewardRealm realm, String crateId, int count, String sourceEventId, String scopeId) {
    public static final int MAX_COUNT = 5;

    public GrantRequest {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(realm, "realm");
        if (crateId == null || crateId.isBlank() || crateId.length() > 64) {
            throw new IllegalArgumentException("crateId");
        }
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("count must be 1.." + MAX_COUNT);
        }
        if (sourceEventId == null || sourceEventId.isBlank() || sourceEventId.length() > 128) {
            throw new IllegalArgumentException("sourceEventId");
        }
        if (scopeId != null && (scopeId.isBlank() || scopeId.length() > 64)) {
            throw new IllegalArgumentException("scopeId");
        }
    }

    public static GrantRequest of(UUID account, RewardRealm realm, String crateId, int count, String sourceEventId) {
        return new GrantRequest(account, realm, crateId, count, sourceEventId, null);
    }
}
