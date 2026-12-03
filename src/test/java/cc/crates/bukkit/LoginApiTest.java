package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Set;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** Discovery of an OpeNLogin-style API on fake plugin objects shaped like the real thing (no login plugin needed). */
class LoginApiTest {
    // ---- the layout CCLobbyGuard reports on the live server: Plugin#getLoginManagement() -> Management#isAuthenticated(String)
    public static class OpenLoginLike {
        private final Management mgmt = new Management();

        public Management getLoginManagement() {
            return mgmt;
        }

        public String getName() {
            return "plsjstlogin";
        }

        public int getCount() {
            return 3;
        }
    }

    public static class Management {
        final Set<String> loggedIn = new java.util.HashSet<>();

        public boolean isAuthenticated(String name) {
            return loggedIn.contains(name);
        }
    }

    // ---- variations a fork might ship
    public static class PlayerArgPlugin {
        private final PlayerArgMgmt mgmt = new PlayerArgMgmt();

        public PlayerArgMgmt getSessions() {
            return mgmt;
        }
    }

    public static class PlayerArgMgmt {
        public boolean isLoggedIn(Player p) {
            return "Alice".equals(p.getName());
        }
    }

    public static class HiddenImplPlugin {
        public Object getManager() {
            return new HiddenMgmt();
        }
    }

    static final class HiddenMgmt {
        public boolean isLogged(String name) {
            return "Alice".equals(name);
        }
    }

    public static class NullManagerPlugin {
        public Management getLoginManagement() {
            return null;
        }
    }

    public static class NoApiPlugin {
        public Object getThing() {
            return new Object();
        }
    }

    private static Player player(String name) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> method.getName().equals("getName") ? name : null);
    }

    @Test
    void bindsToTheLiveServersLayoutAndTracksLogins() throws Exception {
        OpenLoginLike plugin = new OpenLoginLike();
        LoginApi.Discovery d = LoginApi.discover(plugin);
        assertNotNull(d.api(), d.problem());
        assertNull(d.problem());
        assertTrue(d.api().describe().contains("getLoginManagement"), d.api().describe());
        assertTrue(d.api().describe().contains("isAuthenticated(String)"), d.api().describe());

        assertFalse(d.api().isAuthenticated(player("Alice")));
        plugin.getLoginManagement().loggedIn.add("Alice");
        assertTrue(d.api().isAuthenticated(player("Alice")), "the getter is re-read on every check");
        assertFalse(d.api().isAuthenticated(player("Bob")));
    }

    @Test
    void lowerCaseKeyedSessionsStillMatchTheSameAccount() throws Exception {
        OpenLoginLike plugin = new OpenLoginLike();
        plugin.getLoginManagement().loggedIn.add("alice");
        LoginApi api = LoginApi.discover(plugin).api();
        assertTrue(api.isAuthenticated(player("Alice")));
        assertFalse(api.isAuthenticated(player("Carol")));
    }

    @Test
    void playerTypedChecksAreSupported() throws Exception {
        LoginApi api = LoginApi.discover(new PlayerArgPlugin()).api();
        assertNotNull(api);
        assertTrue(api.isAuthenticated(player("Alice")));
        assertFalse(api.isAuthenticated(player("Bob")));
    }

    @Test
    void publicMethodsOfPackagePrivateImplementationsWork() throws Exception {
        LoginApi api = LoginApi.discover(new HiddenImplPlugin()).api();
        assertNotNull(api);
        assertTrue(api.isAuthenticated(player("Alice")));
    }

    @Test
    void unresolvableApisFailClosedWithAReadableReason() {
        LoginApi.Discovery nullMgr = LoginApi.discover(new NullManagerPlugin());
        assertNull(nullMgr.api());
        assertTrue(nullMgr.problem().contains("null"), nullMgr.problem());

        LoginApi.Discovery none = LoginApi.discover(new NoApiPlugin());
        assertNull(none.api());
        assertTrue(none.problem().contains("isAuthenticated"), none.problem());

        LoginApi.Discovery noGetter = LoginApi.discover(new Object());
        assertNull(noGetter.api());
        assertTrue(noGetter.problem().contains("isAuthenticated"), noGetter.problem());
    }

    @Test
    void aFailingLoginCallSurfacesAsAnException() throws Exception {
        OpenLoginLike plugin = new OpenLoginLike();
        LoginApi api = LoginApi.discover(plugin).api();
        assertThrows(NullPointerException.class, () -> api.isAuthenticated(null), "callers fail closed on any exception");
    }

    @Test
    void rootPackageFollowsTheThreeSegmentRule() {
        // 4+ segments: first three ("com.nickuc.openlogin" for com.nickuc.openlogin.bukkit.OpenLoginBukkit)
        assertEquals("java.util.concurrent", LoginApi.rootPackage(java.util.concurrent.ConcurrentHashMap.class));
        // 2-3 segments: everything but the class name
        assertEquals("java.lang", LoginApi.rootPackage(Short.class));
    }
}
