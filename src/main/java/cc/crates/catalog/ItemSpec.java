package cc.crates.catalog;

import java.util.Map;

/**
 * One item line of a reward bundle, independent of Bukkit. Material/enchantment names are validated for 1.16.5
 * by the parser and again by the Bukkit item factory.
 *
 * @param material    Bukkit {@code Material} name
 * @param amount      total amount of this item in the bundle
 * @param enchants    enchantment key (minecraft namespace path) to level; for ENCHANTED_BOOK these are stored enchants
 * @param potionType  Bukkit {@code PotionType} name or null
 * @param upgraded    potion level II
 * @param displayName custom name or null
 * @param special     owner-configurable special item id (e.g. christmas_collectible) or null
 */
public record ItemSpec(String material, int amount, Map<String, Integer> enchants, String potionType,
                       boolean upgraded, String displayName, String special) {
    public ItemSpec {
        enchants = Map.copyOf(enchants == null ? Map.of() : enchants);
        if (amount < 1) {
            throw new IllegalArgumentException("amount");
        }
    }
}
