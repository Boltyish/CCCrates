package cc.crates.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the canonical human-readable reward text into {@link ItemSpec}s. Strict by design: anything it does not
 * understand throws, so catalog amounts and odds can never be silently altered or dropped.
 */
public final class RewardParser {
    private static final Pattern PART = Pattern.compile("^(\\d+)\\s+(.+)$");
    private static final Pattern PAREN = Pattern.compile("^(.+?)\\s+\\((.+)\\)$");
    private static final Pattern WITH = Pattern.compile("^(.+?)\\s+with\\s+(.+)$");
    private static final Pattern ENCH = Pattern.compile("^([A-Za-z ]+?)\\s+(I|II|III|IV|V)$");
    private static final Pattern GEAR = Pattern.compile(
            "^(diamond|iron|golden|netherite|stone|wooden|leather|chainmail) (pickaxe|axe|sword|hoe|shovel|helmet|chestplate|leggings|boots)$");

    private static final Map<String, String> MATERIALS = new LinkedHashMap<>();
    private static final Map<String, String> ENCHANTS = new LinkedHashMap<>();
    private static final Map<String, Integer> ENCHANT_MAX = new LinkedHashMap<>();
    private static final Map<String, String[]> POTIONS = new LinkedHashMap<>();

    static {
        String[][] m = {
                {"bread", "BREAD"}, {"oak logs", "OAK_LOG"}, {"oak log", "OAK_LOG"}, {"iron ingots", "IRON_INGOT"},
                {"iron ingot", "IRON_INGOT"}, {"coal", "COAL"}, {"xp bottles", "EXPERIENCE_BOTTLE"},
                {"xp bottle", "EXPERIENCE_BOTTLE"}, {"golden apple", "GOLDEN_APPLE"}, {"golden apples", "GOLDEN_APPLE"},
                {"diamond", "DIAMOND"}, {"diamonds", "DIAMOND"}, {"gold ingots", "GOLD_INGOT"}, {"gold ingot", "GOLD_INGOT"},
                {"spruce logs", "SPRUCE_LOG"}, {"torches", "TORCH"}, {"redstone", "REDSTONE"}, {"wheat", "WHEAT"},
                {"carrots", "CARROT"}, {"potatoes", "POTATO"}, {"bone meal", "BONE_MEAL"}, {"pumpkins", "PUMPKIN"},
                {"cooked beef", "COOKED_BEEF"}, {"cobblestone", "COBBLESTONE"}, {"stone bricks", "STONE_BRICKS"},
                {"glass", "GLASS"}, {"terracotta", "TERRACOTTA"}, {"lanterns", "LANTERN"}, {"quartz blocks", "QUARTZ_BLOCK"},
                {"quartz", "QUARTZ"}, {"bones", "BONE"}, {"arrows", "ARROW"}, {"string", "STRING"}, {"gunpowder", "GUNPOWDER"},
                {"ender pearls", "ENDER_PEARL"}, {"compass", "COMPASS"}, {"map", "MAP"}, {"shield", "SHIELD"},
                {"cooked porkchops", "COOKED_PORKCHOP"}, {"bow", "BOW"}, {"crossbow", "CROSSBOW"},
                {"netherite scrap", "NETHERITE_SCRAP"}, {"netherite ingot", "NETHERITE_INGOT"},
                {"diamond block", "DIAMOND_BLOCK"}, {"diamond blocks", "DIAMOND_BLOCK"}, {"book", "ENCHANTED_BOOK"},
                {"books", "BOOK"}, {"chorus fruit", "CHORUS_FRUIT"}, {"cookies", "COOKIE"}, {"end stone", "END_STONE"},
                {"lapis lazuli", "LAPIS_LAZULI"}, {"packed ice", "PACKED_ICE"}, {"rotten flesh", "ROTTEN_FLESH"},
                {"snow blocks", "SNOW_BLOCK"}, {"comparators", "COMPARATOR"}, {"pistons", "PISTON"},
                {"redstone torches", "REDSTONE_TORCH"}, {"repeaters", "REPEATER"}, {"oak planks", "OAK_PLANKS"},
                {"spruce planks", "SPRUCE_PLANKS"}, {"blackstone", "BLACKSTONE"}, {"blaze powder", "BLAZE_POWDER"},
                {"leather", "LEATHER"}, {"melon seeds", "MELON_SEEDS"}, {"pumpkin seeds", "PUMPKIN_SEEDS"},
                {"wheat seeds", "WHEAT_SEEDS"}, {"dirt", "DIRT"}, {"stone", "STONE"}, {"feathers", "FEATHER"},
                {"glass bottles", "GLASS_BOTTLE"}, {"glowstone dust", "GLOWSTONE_DUST"}, {"nether wart", "NETHER_WART"},
                {"obsidian", "OBSIDIAN"}, {"purpur blocks", "PURPUR_BLOCK"}, {"sugar cane", "SUGAR_CANE"},
                {"shulker box", "SHULKER_BOX"}, {"shulker shell", "SHULKER_SHELL"}, {"totem of undying", "TOTEM_OF_UNDYING"},
        };
        for (String[] e : m) {
            MATERIALS.put(e[0], e[1]);
        }
        String[][] en = {
                {"protection", "protection", "4"}, {"efficiency", "efficiency", "5"}, {"unbreaking", "unbreaking", "3"},
                {"sharpness", "sharpness", "5"}, {"power", "power", "5"}, {"quick charge", "quick_charge", "3"},
                {"fortune", "fortune", "3"}, {"feather falling", "feather_falling", "4"}, {"mending", "mending", "1"},
        };
        for (String[] e : en) {
            ENCHANTS.put(e[0], e[1]);
            ENCHANT_MAX.put(e[1], Integer.parseInt(e[2]));
        }
        // base potions whose vanilla unextended duration is exactly 3:00; "(3 min)" is validated against that.
        POTIONS.put("strength potion", new String[]{"STRENGTH", "3"});
        POTIONS.put("water breathing potion", new String[]{"WATER_BREATHING", "3"});
        POTIONS.put("fire resistance potion", new String[]{"FIRE_RESISTANCE", "3"});
        POTIONS.put("healing potion", new String[]{"INSTANT_HEAL", "0"});
    }

    private RewardParser() {
    }

    /** Parse a bundle like {@code "2 Golden Apples + 4 Diamonds"}. */
    public static List<ItemSpec> parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Empty reward");
        }
        List<ItemSpec> items = new ArrayList<>();
        for (String part : text.split("\\s\\+\\s")) {
            items.add(parsePart(part.trim(), text));
        }
        return items;
    }

    private static ItemSpec parsePart(String part, String full) {
        if (part.equalsIgnoreCase("Christmas Collectible")) {
            // The canonical text states the collectible without a count: exactly one.
            return new ItemSpec("PAPER", 1, Map.of(), null, false, null, "christmas_collectible");
        }
        Matcher pm = PART.matcher(part);
        if (!pm.matches()) {
            throw new IllegalArgumentException("Bad reward part '" + part + "' in '" + full + "'");
        }
        int amount = Integer.parseInt(pm.group(1));
        String rest = pm.group(2).trim();
        String base = rest;
        String paren = null;
        String with = null;
        Matcher m1 = PAREN.matcher(rest);
        if (m1.matches()) {
            base = m1.group(1).trim();
            paren = m1.group(2).trim();
        } else {
            Matcher m2 = WITH.matcher(rest);
            if (m2.matches()) {
                base = m2.group(1).trim();
                with = m2.group(2).trim();
            }
        }
        String key = base.toLowerCase(Locale.ROOT);

        // Christmas collectible: owner-configurable special item (not a vanilla item).
        if (key.equals("christmas collectible")) {
            if (paren != null || with != null) {
                throw new IllegalArgumentException("Unexpected modifiers on special item: " + part);
            }
            return new ItemSpec("PAPER", amount, Map.of(), null, false, null, "christmas_collectible");
        }

        // Potions: singular/plural forms.
        String potionKey = key.endsWith("potions") ? key.substring(0, key.length() - 1) : key;
        if (POTIONS.containsKey(potionKey)) {
            String[] p = POTIONS.get(potionKey);
            boolean upgraded = false;
            if (p[0].equals("INSTANT_HEAL")) {
                if (paren == null || !(paren.equals("Instant Health I") || paren.equals("Instant Health II"))) {
                    throw new IllegalArgumentException("Healing potion needs level: " + part);
                }
                upgraded = paren.equals("Instant Health II");
            } else if (paren == null || !paren.equals(p[1] + " min")) {
                throw new IllegalArgumentException("Potion duration must match vanilla " + p[1] + " min: " + part);
            }
            return new ItemSpec("POTION", amount, Map.of(), p[0], upgraded, null, null);
        }

        String material = resolveMaterial(key);
        if (material == null) {
            throw new IllegalArgumentException("Unknown item '" + base + "' in '" + full + "'");
        }
        Map<String, Integer> enchants = new LinkedHashMap<>();
        String name = null;
        if (with != null) {
            addEnchant(enchants, with);
        }
        if (paren != null) {
            for (String token : paren.split(",")) {
                token = token.trim();
                if (token.toLowerCase(Locale.ROOT).startsWith("named ")) {
                    name = token.substring(6).trim();
                    if (name.isEmpty()) {
                        throw new IllegalArgumentException("Empty name in " + part);
                    }
                } else {
                    addEnchant(enchants, token);
                }
            }
        }
        if (material.equals("ENCHANTED_BOOK") && enchants.isEmpty()) {
            throw new IllegalArgumentException("Enchanted book without enchantment: " + part);
        }
        if (!enchants.isEmpty() && amount != 1) {
            throw new IllegalArgumentException("Enchanted items must have amount 1: " + part);
        }
        return new ItemSpec(material, amount, enchants, null, false, name, null);
    }

    private static String resolveMaterial(String key) {
        String direct = MATERIALS.get(key);
        if (direct != null) {
            return direct;
        }
        // "Diamond Pickaxe", "Iron Hoe", ...
        Matcher g = GEAR.matcher(key);
        if (g.matches()) {
            String tier = g.group(1);
            String prefix = switch (tier) {
                case "golden" -> "GOLDEN";
                case "wooden" -> "WOODEN";
                default -> tier.toUpperCase(Locale.ROOT);
            };
            return prefix + "_" + g.group(2).toUpperCase(Locale.ROOT);
        }
        return null;
    }

    private static void addEnchant(Map<String, Integer> enchants, String token) {
        String bare = ENCHANTS.get(token.trim().toLowerCase(Locale.ROOT));
        if (bare != null && ENCHANT_MAX.get(bare) == 1) {
            if (enchants.put(bare, 1) != null) {
                throw new IllegalArgumentException("Duplicate enchantment " + bare);
            }
            return;
        }
        Matcher m = ENCH.matcher(token);
        if (!m.matches()) {
            throw new IllegalArgumentException("Unknown modifier '" + token + "'");
        }
        String name = m.group(1).trim().toLowerCase(Locale.ROOT);
        String key = ENCHANTS.get(name);
        if (key == null) {
            throw new IllegalArgumentException("Unknown enchantment '" + m.group(1) + "'");
        }
        int level = switch (m.group(2)) {
            case "I" -> 1;
            case "II" -> 2;
            case "III" -> 3;
            case "IV" -> 4;
            default -> 5;
        };
        if (level > ENCHANT_MAX.get(key)) {
            throw new IllegalArgumentException("Level too high for " + key + ": " + token);
        }
        if (enchants.put(key, level) != null) {
            throw new IllegalArgumentException("Duplicate enchantment " + key);
        }
    }

    /** Names of all enchantments the parser may emit (for validation against the live registry). */
    public static Map<String, Integer> knownEnchantments() {
        return Map.copyOf(ENCHANT_MAX);
    }
}
