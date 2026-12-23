package cc.crates.bukkit;

import java.util.Locale;
import java.util.Map;
import org.bukkit.potion.PotionType;

/**
 * Resolves potion type names, including the pre-1.20.5 names that are still stored in prize catalogues and in
 * persisted outcomes (for example {@code INSTANT_HEAL}), to the Paper 1.21.11 {@link PotionType}.
 * Since 1.20.5 a level II potion is its own type ({@code STRONG_*}) instead of a flag on {@code PotionData}.
 */
public final class Potions {
    private static final Map<String, String> LEGACY = Map.of(
            "SPEED", "SWIFTNESS",
            "SLOW", "SLOWNESS",
            "JUMP", "LEAPING",
            "INSTANT_HEAL", "HEALING",
            "INSTANT_DAMAGE", "HARMING",
            "REGEN", "REGENERATION");

    private Potions() {
    }

    /** @throws IllegalArgumentException for an unknown name or a level II request on a type that has no level II. */
    public static PotionType resolve(String name, boolean upgraded) {
        String key = name.trim().toUpperCase(Locale.ROOT);
        PotionType base = PotionType.valueOf(LEGACY.getOrDefault(key, key));
        if (!upgraded) {
            return base;
        }
        if (!base.isUpgradeable()) {
            throw new IllegalArgumentException("Potion " + name + " has no level II");
        }
        return PotionType.valueOf("STRONG_" + base.name());
    }
}
