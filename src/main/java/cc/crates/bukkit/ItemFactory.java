package cc.crates.bukkit;

import cc.crates.catalog.ItemSpec;
import cc.crates.catalog.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

/** Turns catalog {@link ItemSpec}s into 1.16.5 ItemStacks and simulates inventory capacity. Main thread only. */
public final class ItemFactory {
    private ItemFactory() {
    }

    /** Real items for delivery. Throws IllegalArgumentException on anything not valid for this server. */
    public static List<ItemStack> create(Outcome outcome) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemSpec spec : outcome.items()) {
            out.addAll(create(spec));
        }
        return out;
    }

    public static List<ItemStack> create(ItemSpec spec) {
        Material m = Material.valueOf(cc.crates.compat.LegacyNames.material(spec.material()));
        if (spec.special() != null) {
            // owner-visible special collectible (not a vanilla item); count taken from the spec
            ItemStack s = new ItemStack(m, spec.amount());
            ItemMeta meta = s.getItemMeta();
            meta.setDisplayName(ChatColor.GOLD + "Christmas Collectible");
            meta.setLore(List.of(ChatColor.GRAY + "A festive keepsake from Clark County SMP"));
            s.setItemMeta(meta);
            return List.of(s);
        }
        List<ItemStack> stacks = new ArrayList<>();
        int max = Math.max(1, m.getMaxStackSize());
        int left = spec.amount();
        while (left > 0) {
            int n = Math.min(max, left);
            ItemStack s = new ItemStack(m, n);
            decorate(s, spec);
            stacks.add(s);
            left -= n;
        }
        return stacks;
    }

    private static void decorate(ItemStack stack, ItemSpec spec) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        if (spec.potionType() != null) {
            PotionMeta pm = (PotionMeta) meta;
            pm.setBasePotionType(Potions.resolve(spec.potionType(), spec.upgraded()));
        }
        for (Map.Entry<String, Integer> e : spec.enchants().entrySet()) {
            Enchantment ench = Enchantment.getByKey(NamespacedKey.minecraft(e.getKey()));
            if (ench == null) {
                throw new IllegalArgumentException("Unknown enchantment " + e.getKey());
            }
            if (meta instanceof EnchantmentStorageMeta esm) {
                esm.addStoredEnchant(ench, e.getValue(), false);
            } else if (!meta.addEnchant(ench, e.getValue(), false)) {
                throw new IllegalArgumentException("Cannot apply " + e.getKey() + " " + e.getValue() + " to " + spec.material());
            }
        }
        if (spec.displayName() != null) {
            meta.setDisplayName(ChatColor.GOLD + spec.displayName());
        }
        stack.setItemMeta(meta);
    }

    /** Whether ALL items fit in the player's main storage (36 slots) without dropping anything. */
    public static boolean hasRoom(PlayerInventory inv, List<ItemStack> items) {
        ItemStack[] storage = inv.getStorageContents();
        ItemStack[] sim = new ItemStack[storage.length];
        for (int i = 0; i < storage.length; i++) {
            sim[i] = storage[i] == null || storage[i].getType() == Material.AIR ? null : storage[i].clone();
        }
        for (ItemStack in : items) {
            int left = in.getAmount();
            int max = in.getMaxStackSize();
            for (int i = 0; i < sim.length && left > 0; i++) {
                ItemStack cur = sim[i];
                if (cur != null && cur.isSimilar(in) && cur.getAmount() < max) {
                    int add = Math.min(max - cur.getAmount(), left);
                    cur.setAmount(cur.getAmount() + add);
                    left -= add;
                }
            }
            for (int i = 0; i < sim.length && left > 0; i++) {
                if (sim[i] == null) {
                    ItemStack c = in.clone();
                    int add = Math.min(max, left);
                    c.setAmount(add);
                    sim[i] = c;
                    left -= add;
                }
            }
            if (left > 0) {
                return false;
            }
        }
        return true;
    }

    /** Human-readable bundle lines for GUI lore, e.g. "2x Golden Apple". */
    public static List<String> describe(Outcome outcome) {
        List<String> lines = new ArrayList<>();
        for (ItemSpec s : outcome.items()) {
            StringBuilder b = new StringBuilder();
            b.append(s.amount()).append("x ");
            if (s.special() != null) {
                b.append("Christmas Collectible");
            } else if (s.potionType() != null) {
                b.append(pretty(s.potionType())).append(s.upgraded() ? " II" : "").append(" Potion");
            } else {
                b.append(pretty(s.material()));
            }
            if (s.displayName() != null) {
                b.append(" \"").append(s.displayName()).append('"');
            }
            if (!s.enchants().isEmpty()) {
                b.append(" (");
                boolean first = true;
                for (Map.Entry<String, Integer> e : s.enchants().entrySet()) {
                    if (!first) {
                        b.append(", ");
                    }
                    first = false;
                    b.append(pretty(e.getKey())).append(' ').append(roman(e.getValue()));
                }
                b.append(')');
            }
            lines.add(b.toString());
        }
        return lines;
    }

    private static String roman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            default -> "V";
        };
    }

    public static String pretty(String enumName) {
        StringBuilder b = new StringBuilder();
        for (String w : enumName.toLowerCase(Locale.ROOT).split("_")) {
            if (b.length() > 0) {
                b.append(' ');
            }
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    /** Icon for GUIs: the first (most valuable-looking) item of the bundle. */
    public static ItemStack icon(Outcome outcome) {
        ItemSpec first = outcome.items().get(0);
        ItemStack s = new ItemStack(Material.valueOf(cc.crates.compat.LegacyNames.material(first.material())), Math.min(first.amount(), 64));
        if (s.getMaxStackSize() == 1) {
            s.setAmount(1);
        }
        return s;
    }
}
