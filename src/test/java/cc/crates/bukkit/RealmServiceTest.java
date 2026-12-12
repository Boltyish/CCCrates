package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.api.RewardRealm;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RealmServiceTest {
    private BukkitKit k;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
    }

    @AfterEach
    void down() {
        k.close();
    }

    @Test
    void verifiedAuthenticatedSettledPlayerGetsSurvivalScope() {
        PlayerMock p = k.player("Alex", k.survival);
        var sc = k.realms.scopeOf(p);
        assertTrue(sc.isPresent());
        assertEquals(RewardRealm.SURVIVAL, sc.get().realm());
        assertEquals(p.getUniqueId(), sc.get().account());
        assertTrue(k.realms.scopeOf(k.player("Nethery", k.nether)).isPresent());
    }

    @Test
    void lobbyAndUnknownWorldsHaveNoRealm() {
        assertTrue(k.realms.scopeOf(k.player("InLobby", k.lobby)).isEmpty());
        assertTrue(k.realms.scopeOf(k.player("InOneBlock", k.oneblockWorld)).isEmpty());
    }

    @Test
    void unauthenticatedPlayerIsDenied() {
        PlayerMock p = k.player("Alex", k.survival);
        k.authenticated.remove("Alex");
        assertTrue(k.realms.scopeOf(p).isEmpty());
    }

    @Test
    void unsettledTransitionIsDenied() {
        PlayerMock p = k.player("Alex", k.survival);
        k.transitions.begin(p);
        assertTrue(k.realms.scopeOf(p).isEmpty(), "just changed world: must wait for settle ticks");
        k.kit.clock.advanceSeconds(2);
        assertTrue(k.realms.scopeOf(p).isPresent());
    }

    @Test
    void wrongMyWorldsGroupLocksTheWorld() {
        k.groups.put("world", "someone-elses-group");
        k.realms.rebuild();
        assertTrue(k.realms.scopeOf(k.player("Alex", k.survival)).isEmpty());
        assertTrue(k.realms.diagnostics().stream().anyMatch(d -> d.contains("MyWorlds group")));
    }

    @Test
    void unknownGroupFailsClosed() {
        k.groups.remove("world");
        k.realms.rebuild();
        assertTrue(k.realms.scopeOf(k.player("Alex", k.survival)).isEmpty());
    }

    @Test
    void uuidMismatchOrBlankLocksTheWorld() {
        k.reconfigure(y -> y.set("realms.survival.worlds", List.of(Map.of("name", "world", "uuid", ""))));
        assertTrue(k.realms.scopeOf(k.player("Alex", k.survival)).isEmpty());
        k.reconfigure(y -> y.set("realms.survival.worlds",
                List.of(Map.of("name", "world", "uuid", java.util.UUID.randomUUID().toString()))));
        assertTrue(k.realms.scopeOf(k.player("Bob", k.survival)).isEmpty());
    }

    @Test
    void guardedWorldCanNeverBeARewardWorld() {
        k.reconfigure(y -> y.set("realms.survival.worlds", List.of(
                Map.of("name", "lobby", "uuid", k.lobby.getUID().toString()))));
        k.groups.put("lobby", "world");
        k.realms.rebuild();
        assertTrue(k.realms.scopeOf(k.player("Alex", k.lobby)).isEmpty());
    }

    @Test
    void oneBlockRealmStaysDisabledByDefaultEvenIfWorldIsListed() {
        k.reconfigure(y -> {
            y.set("realms.oneblock.enabled", true);
            y.set("realms.oneblock.inventory-group", "oneblock");
            y.set("realms.oneblock.worlds", List.of(Map.of("name", "oneblock_world", "uuid", k.oneblockWorld.getUID().toString())));
        });
        assertFalse(k.realms.scopeOf(k.player("Alex", k.oneblockWorld)).isPresent(),
                "isolation-verified is false, so OneBlock stays locked");
    }

    @Test
    void sharedInventoryGroupAcrossRealmsRefusesTheWholeGate() {
        k.reconfigure(y -> {
            y.set("realms.oneblock.enabled", true);
            y.set("realms.oneblock.isolation-verified", true);
            y.set("realms.oneblock.inventory-group", "world");
            y.set("realms.oneblock.worlds", List.of(Map.of("name", "oneblock_world", "uuid", k.oneblockWorld.getUID().toString())));
        });
        k.groups.put("oneblock_world", "world");
        k.realms.rebuild();
        assertTrue(k.realms.scopeOf(k.player("Alex", k.survival)).isEmpty(), "shared group: everything locked");
        assertTrue(k.realms.diagnostics().stream().anyMatch(d -> d.contains("REFUSED")));
    }

    @Test
    void denialReasonNamesTheFailingFactAndIsEmptyWhenEligible() {
        PlayerMock p = k.player("Alex", k.survival);
        assertTrue(k.realms.denialReason(p).isEmpty());

        k.authenticated.remove("Alex");
        assertTrue(k.realms.denialReason(p).orElseThrow().contains("not logged in"));
        k.authenticated.add("Alex");

        k.transitions.begin(p);
        assertTrue(k.realms.denialReason(p).orElseThrow().contains("switching"));
        k.kit.clock.advanceSeconds(2);
        assertTrue(k.realms.denialReason(p).isEmpty());

        PlayerMock lobby = k.player("InLobby", k.lobby);
        assertTrue(k.realms.denialReason(lobby).orElseThrow().contains("not a crate world"));
    }

    @Test
    void movingToLobbyRevokesScopeImmediately() {
        PlayerMock p = k.player("Alex", k.survival);
        var scope = k.realms.scopeOf(p).orElseThrow();
        assertTrue(k.realms.mayRedeem(p, scope));
        p.teleport(k.lobby.getSpawnLocation());
        assertFalse(k.realms.mayRedeem(p, scope));
    }
}
