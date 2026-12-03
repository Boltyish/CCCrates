package cc.crates;

import static org.junit.jupiter.api.Assertions.*;

import cc.crates.api.RewardRealm;
import cc.crates.catalog.Outcome;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import cc.crates.service.CrateService;
import cc.crates.service.DeliveryService;
import cc.crates.service.DeliveryService.Result;
import cc.crates.service.DeliveryService.Stage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DeliveryTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    /** Fake player state. */
    static final class FakePort implements DeliveryService.Port {
        Scope scope = new Scope(A, RewardRealm.SURVIVAL);
        boolean room = true;
        boolean completeGive = true;
        final List<String> given = new ArrayList<>();

        @Override
        public Optional<Scope> currentScope(UUID account) {
            return account.equals(A) ? Optional.ofNullable(scope) : Optional.empty();
        }

        @Override
        public boolean hasRoom(UUID account, Outcome outcome) {
            return room;
        }

        @Override
        public boolean give(UUID account, Outcome outcome) {
            given.add(outcome.id());
            return completeGive;
        }
    }

    Claim pendingClaim(Kit k) {
        k.service.adminGrantForTest(A, "rare", 0);
        return k.service.open(new Scope(A, RewardRealm.SURVIVAL), "rare", false).join().claim();
    }

    @Test
    void deliversOnceAndOnlyOnce() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, null);
        Claim c = pendingClaim(k);
        assertEquals(Result.DELIVERED, d.deliver(c).join());
        assertEquals(Result.BUSY, d.deliver(c).join(), "a second attempt loses the compare-and-set");
        assertEquals(1, port.given.size());
        assertEquals(1, k.service.claims(new Scope(A, RewardRealm.SURVIVAL), Claim.State.DELIVERED).join().size());
    }

    @Test
    void wrongRealmNeverDeliversConsumesOrDrops() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, null);
        Claim c = pendingClaim(k);
        port.scope = new Scope(A, RewardRealm.ONEBLOCK);
        assertEquals(Result.NOT_IN_REALM, d.deliver(c).join());
        port.scope = null; // lobby / unauthenticated / unverified group
        assertEquals(Result.NOT_IN_REALM, d.deliver(c).join());
        assertTrue(port.given.isEmpty());
        assertEquals(1, k.service.claims(new Scope(A, RewardRealm.SURVIVAL), Claim.State.PENDING).join().size());
    }

    @Test
    void fullInventoryKeepsThePrizeInTheMailbox() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, null);
        Claim c = pendingClaim(k);
        port.room = false;
        assertEquals(Result.NO_ROOM, d.deliver(c).join());
        assertTrue(port.given.isEmpty());
        port.room = true;
        assertEquals(1, d.deliverAll(new Scope(A, RewardRealm.SURVIVAL)).join());
    }

    @Test
    void playerMovesRealmBetweenMarkAndGiveRevertsToPending() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, stage -> {
            if (stage == Stage.AFTER_MARK_DELIVERING) {
                port.scope = null; // player teleported to the lobby right after the database stage
            }
        });
        Claim c = pendingClaim(k);
        assertEquals(Result.NOT_IN_REALM, d.deliver(c).join());
        assertTrue(port.given.isEmpty());
        assertEquals(1, k.service.claims(new Scope(A, RewardRealm.SURVIVAL), Claim.State.PENDING).join().size(), "reverted, not lost");
    }

    @Test
    void crashAfterDatabaseStageBeforeInventoryNothingGivenBecomesUncertain() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        AtomicReference<Stage> crashAt = new AtomicReference<>(Stage.AFTER_MARK_DELIVERING);
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, stage -> {
            if (stage == crashAt.get()) {
                throw new IllegalStateException("simulated crash at " + stage);
            }
        });
        Claim c = pendingClaim(k);
        assertThrows(Exception.class, () -> d.deliver(c).join());
        assertTrue(port.given.isEmpty());
        // restart
        assertEquals(1, k.service.recoverOnStartup().join());
        Scope s = new Scope(A, RewardRealm.SURVIVAL);
        assertEquals(1, k.service.claims(s, Claim.State.UNCERTAIN).join().size());
        // the uncertain claim is never auto-delivered
        DeliveryService after = new DeliveryService(k.service, port, Runnable::run, null);
        assertEquals(0, after.deliverAll(s).join());
        assertTrue(port.given.isEmpty());
    }

    @Test
    void crashAfterInventoryBeforeDatabaseConfirmBecomesUncertainAndIsNeverRedelivered() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, stage -> {
            if (stage == Stage.AFTER_INVENTORY) {
                throw new IllegalStateException("simulated crash");
            }
        });
        Claim c = pendingClaim(k);
        assertThrows(Exception.class, () -> d.deliver(c).join());
        assertEquals(1, port.given.size(), "items reached the player before the crash");
        k.service.recoverOnStartup().join();
        Scope s = new Scope(A, RewardRealm.SURVIVAL);
        assertEquals(1, k.service.claims(s, Claim.State.UNCERTAIN).join().size());
        assertEquals(0, new DeliveryService(k.service, port, Runnable::run, null).deliverAll(s).join());
        assertEquals(1, port.given.size(), "no second delivery");
        // owner confirms what actually happened
        assertTrue(k.service.resolveUncertain(c.id(), Claim.State.DELIVERED, "owner").join());
    }

    @Test
    void incompleteInventoryAddIsMarkedUncertainNotSilentlyLost() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        port.completeGive = false;
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, null);
        Claim c = pendingClaim(k);
        assertEquals(Result.UNCERTAIN, d.deliver(c).join());
        assertEquals(1, k.service.uncertainClaims().join().size());
    }

    @Test
    void databaseFailureAtTransitionLeavesNoDeliveredState() throws Exception {
        Kit k = new Kit();
        FakePort port = new FakePort();
        DeliveryService d = new DeliveryService(k.service, port, Runnable::run, null);
        Claim c = pendingClaim(k);
        k.db.close();
        assertThrows(Exception.class, () -> d.deliver(c).join());
        assertTrue(port.given.isEmpty(), "nothing is handed over unless the DELIVERING state was persisted first");
    }
}
