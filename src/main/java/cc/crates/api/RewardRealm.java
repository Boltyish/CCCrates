package cc.crates.api;

import java.util.Locale;
import java.util.Optional;

/** Stable database/API namespaces. There is deliberately no lobby reward realm. */
public enum RewardRealm {
    SURVIVAL("survival"),
    ONEBLOCK("oneblock");

    private final String id;

    RewardRealm(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** Strict parse of a stored/API id; never accepts arbitrary user strings as new realms. */
    public static Optional<RewardRealm> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        for (RewardRealm r : values()) {
            if (r.id.equals(t)) {
                return Optional.of(r);
            }
        }
        return Optional.empty();
    }
}
