package cc.crates.bukkit;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.bukkit.entity.Player;

/**
 * Reflective binding to an OpeNLogin-style "is this player logged in" API. Nothing about the login plugin's class or
 * method names is hard-coded: like CCLobbyGuard, the binding is DISCOVERED from the live plugin object:
 * <ol>
 *   <li>candidate getters are public, static-free, zero-argument {@code get*} methods of the plugin object that return a
 *       non-primitive, non-String value and are declared inside the plugin's own package tree;</li>
 *   <li>the first getter whose (non-null) result has a public {@code boolean} method named {@code isAuthenticated},
 *       {@code isLogged}, {@code isLoggedIn}, {@code isAuthorized} or {@code isLogin} taking a single {@code String}
 *       (player name) or {@code Player} argument is bound.</li>
 * </ol>
 * The getter is invoked again on every check, so a login manager that is replaced at runtime is always current.
 * Anything unresolvable is reported as a problem string and the caller fails closed.
 */
final class LoginApi {
    static final List<String> CHECKS = List.of("isAuthenticated", "isLogged", "isLoggedIn", "isAuthorized", "isLogin");

    /** Outcome of a discovery attempt: exactly one of {@code api} and {@code problem} is non-null. */
    record Discovery(LoginApi api, String problem) {
    }

    private final Object plugin;
    private final Method getter;
    private final Method check;
    private final boolean byName;

    private LoginApi(Object plugin, Method getter, Method check) {
        this.plugin = plugin;
        this.getter = getter;
        this.check = check;
        this.byName = check.getParameterTypes()[0] == String.class;
    }

    static Discovery discover(Object plugin) {
        Class<?> type = plugin.getClass();
        String root = rootPackage(type);
        List<Method> getters = ownGetters(type, root);
        if (getters.isEmpty()) {
            return new Discovery(null, "no login-manager getter found on " + type.getSimpleName() + " (package " + root + ")");
        }
        List<String> tried = new ArrayList<>();
        for (Method g : getters) {
            Object manager = invokeQuietly(g, plugin);
            if (manager == null) {
                tried.add(g.getName() + "()=null");
                continue;
            }
            Method c = findCheck(manager.getClass());
            if (c != null) {
                return new Discovery(new LoginApi(plugin, g, c), null);
            }
            tried.add(g.getName() + "()->" + manager.getClass().getSimpleName());
        }
        return new Discovery(null, "no " + CHECKS + " method found via " + tried);
    }

    /** Fresh check for one player. Throws when the API call itself fails (the caller fails closed and reports it). */
    boolean isAuthenticated(Player player) throws ReflectiveOperationException {
        Object manager = getter.invoke(plugin);
        if (manager == null) {
            throw new IllegalStateException(getter.getName() + "() returned null");
        }
        if (!byName) {
            return truth(call(manager, player));
        }
        String name = player.getName();
        if (truth(call(manager, name))) {
            return true;
        }
        // Minecraft names are case-insensitive accounts; some login plugins key their session set in lower case.
        String lower = name.toLowerCase(Locale.ROOT);
        return !lower.equals(name) && truth(call(manager, lower));
    }

    String describe() {
        return plugin.getClass().getSimpleName() + "#" + getter.getName() + "() -> "
                + check.getDeclaringClass().getSimpleName() + "#" + check.getName() + "(" + check.getParameterTypes()[0].getSimpleName() + ")";
    }

    private Object call(Object manager, Object arg) throws ReflectiveOperationException {
        return check.invoke(manager, arg);
    }

    private static boolean truth(Object r) {
        return r instanceof Boolean b && b;
    }

    // ------------------------------------------------------------------------------------------------ discovery

    static String rootPackage(Class<?> c) {
        String[] parts = c.getName().split("\\.");
        if (parts.length >= 4) {
            return String.join(".", Arrays.copyOf(parts, 3));
        }
        if (parts.length > 1) {
            return String.join(".", Arrays.copyOf(parts, parts.length - 1));
        }
        return c.getName();
    }

    private static List<Method> ownGetters(Class<?> c, String root) {
        List<Method> out = new ArrayList<>();
        for (Method m : c.getMethods()) {
            Class<?> r = m.getReturnType();
            if (m.getParameterCount() == 0 && r != void.class && !r.isPrimitive() && r != String.class
                    && !Modifier.isStatic(m.getModifiers()) && m.getName().startsWith("get")
                    && m.getDeclaringClass().getName().startsWith(root)) {
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(Method::getName));
        return out;
    }

    private static Method findCheck(Class<?> c) {
        for (String name : CHECKS) {
            for (Method m : c.getMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != 1
                        || (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class)) {
                    continue;
                }
                Class<?> p = m.getParameterTypes()[0];
                if (p == String.class || (p != Object.class && p.isAssignableFrom(Player.class))) {
                    makeAccessible(m);
                    return m;
                }
            }
        }
        return null;
    }

    private static Object invokeQuietly(Method m, Object target) {
        try {
            makeAccessible(m);
            return m.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Public methods of package-private implementation classes still need this; harmless when already accessible. */
    private static void makeAccessible(Method m) {
        try {
            m.setAccessible(true);
        } catch (RuntimeException ignored) {
            // not accessible: the invocation reports the real problem
        }
    }
}
