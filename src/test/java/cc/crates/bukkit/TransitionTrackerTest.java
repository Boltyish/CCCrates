package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class TransitionTrackerTest {
    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> method.getName().equals("getUniqueId") ? id : null);
    }

    @Test
    void aPlayerNeverObservedIsDeniedOnlyForTheSettleWindowNotForever() {
        AtomicLong now = new AtomicLong(1_000);
        TransitionTracker t = new TransitionTracker(now::get, () -> 20);
        Player p = player(UUID.randomUUID());
        assertFalse(t.isSettled(p), "first sight starts the 1s window");
        now.addAndGet(500);
        assertFalse(t.isSettled(p));
        now.addAndGet(600);
        assertTrue(t.isSettled(p), "settled once the window has passed, even though no join event was ever seen");
    }

    @Test
    void zeroSettleTicksNeverBlocks() {
        TransitionTracker t = new TransitionTracker(() -> 5L, () -> 0);
        assertTrue(t.isSettled(player(UUID.randomUUID())));
    }

    @Test
    void beginRestartsTheWindowForAKnownPlayer() {
        AtomicLong now = new AtomicLong(0);
        TransitionTracker t = new TransitionTracker(now::get, () -> 20);
        Player p = player(UUID.randomUUID());
        t.begin(p);
        now.set(1_100);
        assertTrue(t.isSettled(p));
        t.begin(p);
        assertFalse(t.isSettled(p));
    }
}
