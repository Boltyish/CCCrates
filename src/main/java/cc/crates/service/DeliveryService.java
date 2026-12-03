package cc.crates.service;

import cc.crates.catalog.Outcome;
import cc.crates.realm.RealmGate.Scope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Delivery of persisted prizes. The transactional entitlement (SQLite) and the Bukkit inventory mutation are two
 * separate stages; this class never pretends they are atomic:
 * <pre>
 *  PENDING --(db CAS)--> DELIVERING --(main thread: revalidate, add items)--> (db CAS) DELIVERED
 * </pre>
 * A crash after DELIVERING is persisted leaves the claim DELIVERING, which startup recovery converts to UNCERTAIN
 * for owner reconciliation. Uncertain claims are never auto-redelivered or discarded. Delivery is all-or-nothing per
 * prize (never a partial split) and falls back to the pending mailbox instead of dropping items on the floor.
 */
public final class DeliveryService {
    public enum Stage { AFTER_MARK_DELIVERING, AFTER_INVENTORY }

    public enum Result { DELIVERED, NOT_IN_REALM, NO_ROOM, BUSY, UNCERTAIN }

    /** Bukkit-facing operations; every method is invoked on the main thread only. */
    public interface Port {
        /** Verified realm scope of the ONLINE player right now (auth, world uuid, inventory group, settled); empty = deny. */
        Optional<Scope> currentScope(UUID account);

        boolean hasRoom(UUID account, Outcome outcome);

        /** Add every item or none; true only when the whole prize was added. */
        boolean give(UUID account, Outcome outcome);
    }

    /** Test seam simulating a crash at a stage by throwing. */
    @FunctionalInterface
    public interface FaultInjector {
        void at(Stage stage);
    }

    private final CrateService service;
    private final Port port;
    private final Executor main;
    private final FaultInjector faults;

    public DeliveryService(CrateService service, Port port, Executor main, FaultInjector faults) {
        this.service = service;
        this.port = port;
        this.main = main;
        this.faults = faults == null ? s -> { } : faults;
    }

    /** Attempt delivery of one PENDING claim. Call on the main thread. */
    public CompletableFuture<Result> deliver(Claim claim) {
        if (!stillValid(claim)) {
            return CompletableFuture.completedFuture(Result.NOT_IN_REALM);
        }
        if (!port.hasRoom(claim.account(), claim.outcome())) {
            return CompletableFuture.completedFuture(Result.NO_ROOM);
        }
        Scope scope = new Scope(claim.account(), claim.realm());
        return service.transition(scope, claim.id(), Claim.State.PENDING, Claim.State.DELIVERING, null)
                .thenComposeAsync(won -> {
                    if (!won) {
                        return CompletableFuture.completedFuture(Result.BUSY);
                    }
                    faults.at(Stage.AFTER_MARK_DELIVERING);
                    // revalidate: the player may have left, changed world or filled the inventory meanwhile
                    if (!stillValid(claim) || !port.hasRoom(claim.account(), claim.outcome())) {
                        return service.transition(scope, claim.id(), Claim.State.DELIVERING, Claim.State.PENDING, "delivery deferred")
                                .thenApply(b -> stillValid(claim) ? Result.NO_ROOM : Result.NOT_IN_REALM);
                    }
                    boolean complete = port.give(claim.account(), claim.outcome());
                    faults.at(Stage.AFTER_INVENTORY);
                    if (complete) {
                        return service.transition(scope, claim.id(), Claim.State.DELIVERING, Claim.State.DELIVERED, null)
                                .thenApply(b -> b ? Result.DELIVERED : Result.UNCERTAIN);
                    }
                    return service.transition(scope, claim.id(), Claim.State.DELIVERING, Claim.State.UNCERTAIN,
                            "inventory add reported incomplete").thenApply(b -> Result.UNCERTAIN);
                }, main);
    }

    /** Deliver every PENDING claim of the scope sequentially (stops at the first non-delivered claim). */
    public CompletableFuture<Integer> deliverAll(Scope scope) {
        return service.claims(scope, Claim.State.PENDING).thenComposeAsync(list -> deliverNext(list, 0, 0), main);
    }

    private CompletableFuture<Integer> deliverNext(List<Claim> list, int index, int delivered) {
        if (index >= list.size()) {
            return CompletableFuture.completedFuture(delivered);
        }
        return deliver(list.get(index)).thenComposeAsync(r -> r == Result.DELIVERED
                ? deliverNext(list, index + 1, delivered + 1)
                : CompletableFuture.completedFuture(delivered), main);
    }

    private boolean stillValid(Claim claim) {
        return port.currentScope(claim.account())
                .filter(s -> s.account().equals(claim.account()) && s.realm() == claim.realm())
                .isPresent();
    }
}
