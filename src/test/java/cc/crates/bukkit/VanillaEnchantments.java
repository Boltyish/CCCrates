package cc.crates.bukkit;

import be.seeseemelk.mockbukkit.enchantments.EnchantmentMock;
import java.lang.reflect.Field;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;

/**
 * TEST-ONLY vanilla 1.16.5 enchantment rules. MockBukkit's EnchantmentMock is a stub (start/max level 0, nothing is
 * applicable), so a strict production path such as addEnchant(.., false) could never pass under it. This table gives the
 * stubs real maximum levels and provides an independent applicability check for catalog validation.
 */
final class VanillaEnchantments {
    static final Map<String, Integer> MAX = Map.ofEntries(
            Map.entry("protection", 4), Map.entry("fire_protection", 4), Map.entry("feather_falling", 4),
            Map.entry("blast_protection", 4), Map.entry("projectile_protection", 4), Map.entry("respiration", 3),
            Map.entry("aqua_affinity", 1), Map.entry("thorns", 3), Map.entry("depth_strider", 3), Map.entry("frost_walker", 2),
            Map.entry("binding_curse", 1), Map.entry("sharpness", 5), Map.entry("smite", 5), Map.entry("bane_of_arthropods", 5),
            Map.entry("knockback", 2), Map.entry("fire_aspect", 2), Map.entry("looting", 3), Map.entry("sweeping", 3),
            Map.entry("efficiency", 5), Map.entry("silk_touch", 1), Map.entry("unbreaking", 3), Map.entry("fortune", 3),
            Map.entry("power", 5), Map.entry("punch", 2), Map.entry("flame", 1), Map.entry("infinity", 1),
            Map.entry("luck_of_the_sea", 3), Map.entry("lure", 3), Map.entry("loyalty", 3), Map.entry("impaling", 5),
            Map.entry("riptide", 3), Map.entry("channeling", 1), Map.entry("multishot", 1), Map.entry("quick_charge", 3),
            Map.entry("piercing", 4), Map.entry("mending", 1), Map.entry("vanishing_curse", 1));

    private VanillaEnchantments() {
    }

    static void install() {
        try {
            Field start = EnchantmentMock.class.getDeclaredField("startLevel");
            Field max = EnchantmentMock.class.getDeclaredField("maxLevel");
            start.setAccessible(true);
            max.setAccessible(true);
            for (Enchantment e : Enchantment.values()) {
                Integer m = MAX.get(e.getKey().getKey());
                if (m != null && e instanceof EnchantmentMock) {
                    start.setInt(e, 1);
                    max.setInt(e, m);
                }
            }
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Independent vanilla applicability (enchanting table / anvil) for the categories the catalog uses. */
    static boolean applicable(String enchant, Material m, boolean book) {
        if (book) {
            return MAX.containsKey(enchant);
        }
        String n = m.name();
        boolean armor = n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS");
        boolean sword = n.endsWith("_SWORD");
        boolean axe = n.endsWith("_AXE");
        boolean pickaxe = n.endsWith("_PICKAXE");
        boolean shovel = n.endsWith("_SHOVEL");
        boolean hoe = n.endsWith("_HOE");
        boolean tool = pickaxe || shovel || axe || hoe;
        boolean breakable = armor || sword || tool || m == Material.BOW || m == Material.CROSSBOW || m == Material.SHIELD
                || m == Material.FISHING_ROD || m == Material.TRIDENT || m == Material.ELYTRA || m == Material.SHEARS;
        return switch (enchant) {
            case "protection", "fire_protection", "blast_protection", "projectile_protection", "thorns" -> armor;
            case "feather_falling", "depth_strider", "frost_walker" -> n.endsWith("_BOOTS");
            case "respiration", "aqua_affinity" -> n.endsWith("_HELMET");
            case "sharpness", "smite", "bane_of_arthropods" -> sword || axe;
            case "knockback", "fire_aspect", "looting", "sweeping" -> sword;
            case "efficiency", "silk_touch", "fortune" -> tool || (enchant.equals("efficiency") && m == Material.SHEARS);
            case "unbreaking", "mending" -> breakable;
            case "power", "punch", "flame", "infinity" -> m == Material.BOW;
            case "multishot", "quick_charge", "piercing" -> m == Material.CROSSBOW;
            case "luck_of_the_sea", "lure" -> m == Material.FISHING_ROD;
            case "loyalty", "impaling", "riptide", "channeling" -> m == Material.TRIDENT;
            default -> false;
        };
    }
}
