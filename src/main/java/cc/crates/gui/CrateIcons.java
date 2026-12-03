package cc.crates.gui;

import java.util.Map;
import org.bukkit.Material;

/** Cosmetic icon per crate id (purely visual). */
public final class CrateIcons {
    private static final Map<String, Material> ICONS = Map.ofEntries(
            Map.entry("common", Material.OAK_PLANKS), Map.entry("rare", Material.GOLD_INGOT), Map.entry("epic", Material.DIAMOND),
            Map.entry("legendary", Material.NETHERITE_SCRAP), Map.entry("mythic", Material.NETHER_STAR),
            Map.entry("miner", Material.IRON_PICKAXE), Map.entry("farmer", Material.IRON_HOE), Map.entry("builder", Material.BRICKS),
            Map.entry("hunter", Material.BOW), Map.entry("explorer", Material.COMPASS), Map.entry("warrior", Material.IRON_SWORD),
            Map.entry("berserker", Material.IRON_AXE), Map.entry("guardian", Material.SHIELD), Map.entry("archer", Material.CROSSBOW),
            Map.entry("alchemist", Material.BREWING_STAND), Map.entry("enchanter", Material.ENCHANTING_TABLE),
            Map.entry("lifesteal", Material.GOLDEN_APPLE), Map.entry("champion", Material.GOLDEN_SWORD), Map.entry("daily", Material.CLOCK),
            Map.entry("weekly", Material.MAP), Map.entry("monthly", Material.FILLED_MAP), Map.entry("vote", Material.PAPER),
            Map.entry("event", Material.FIREWORK_ROCKET), Map.entry("mystery", Material.ENDER_EYE), Map.entry("inferno", Material.BLAZE_POWDER),
            Map.entry("void", Material.END_STONE), Map.entry("frostbite", Material.PACKED_ICE), Map.entry("nightmare", Material.ROTTEN_FLESH),
            Map.entry("treasure", Material.ENDER_CHEST), Map.entry("new_horizons", Material.BEACON), Map.entry("present", Material.RED_WOOL),
            Map.entry("frostfall", Material.SNOWBALL), Map.entry("santas", Material.CHEST));

    private CrateIcons() {
    }

    public static Material of(String crateId) {
        Material m = ICONS.get(crateId);
        if (m != null) {
            return m;
        }
        return crateId.startsWith("oneblock:") ? Material.GRASS_BLOCK : Material.CHEST;
    }
}
