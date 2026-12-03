package cc.crates.service;

import cc.crates.api.RewardRealm;
import cc.crates.catalog.Outcome;
import java.util.UUID;

/** A persisted opening: the selected prize and its delivery state. */
public record Claim(String id, RewardRealm realm, UUID account, String crateId, Outcome outcome, State state,
                    long createdAt, long updatedAt, String note) {
    public enum State {
        /** Selected and persisted; waiting for delivery in the owning realm (pending mailbox). */
        PENDING,
        /** Delivery attempt in flight. If found after a restart the state cannot be proven: becomes UNCERTAIN. */
        DELIVERING,
        DELIVERED,
        /** Outcome of delivery unknown (crash between stages). Needs owner reconciliation; never auto-redelivered. */
        UNCERTAIN,
        /** Owner voided the claim after reconciliation. */
        VOID
    }
}
