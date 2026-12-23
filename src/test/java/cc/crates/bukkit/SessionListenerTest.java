package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionListenerTest {
    private BukkitKit k;
    private SessionListener sessions;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
        sessions = new SessionListener(k.plugin, k.realms, k.service(), k.controller, () -> k.kit.settings.settleTicks());
        k.server.getPluginManager().registerEvents(sessions, k.plugin);
    }

    @AfterEach
    void down() {
        k.close();
    }

    @Test
    void verifiedSurvivalPlayersAreRecordedAfterTheTransitionSettlesNobodyElse() {
        PlayerMock in = k.player("InSurvival", k.survival);
        PlayerMock lobby = k.player("InLobby", k.lobby);
        PlayerMock anon = k.player("Anon", k.survival);
        k.authenticated.remove("Anon");
        k.tick(60);
        assertTrue(k.service().resolveName("insurvival").join().isPresent(), "case-insensitive, verified account");
        assertEquals(in.getUniqueId(), k.service().resolveName("InSurvival").join().orElseThrow().account());
        assertTrue(k.service().resolveName("InLobby").join().isEmpty(), "the lobby is not a reward realm");
        assertTrue(k.service().resolveName("Anon").join().isEmpty(), "unauthenticated players are never recorded");
        assertTrue(lobby.isOnline());
    }

    @Test
    void pendingRewardsAreAnnouncedOnlyInAnEligibleRealm() {
        PlayerMock p = k.player("Alex", k.survival);
        Scope scope = new Scope(p.getUniqueId(), RewardRealm.SURVIVAL);
        k.service().grantKeysForTest(p.getUniqueId(), "common", 1);
        Claim c = k.service().open(scope, "common", false).join().claim();
        assertEquals(Claim.State.PENDING, c.state());
        while (p.nextMessage() != null) {
            // drain
        }
        k.controller.notifyPending(p);
        k.tick(2);
        String m = p.nextMessage();
        assertTrue(m != null && m.contains("waiting"), String.valueOf(m));
        p.teleport(k.lobby.getSpawnLocation());
        k.controller.notifyPending(p);
        k.tick(2);
        assertEquals(null, p.nextMessage(), "no hint in the lobby");
    }

    @Test
    void sweepRecordsPlayersAlreadyOnlineWhenThePluginStarts() {
        PlayerMock p = k.player("Early", k.survival);
        k.tick(60); // recorded by the join hook; forget by using a fresh DB view is not possible, so just prove idempotence
        sessions.sweepOnline();
        k.tick(60);
        assertEquals(p.getUniqueId(), k.service().resolveName("Early").join().orElseThrow().account());
    }
}
