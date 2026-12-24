package cc.crates.gui;

import cc.crates.bukkit.ItemFactory;
import cc.crates.bukkit.Msg;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.Outcome;
import cc.crates.service.CrateService;
import cc.crates.service.Claim;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Purple/gold inventory builders. Pure presentation: nothing here changes state. */
public final class Guis {
    public static final int[] INTERIOR_54 = interior(54);
    public static final int[] PREVIEW_SLOTS = {10, 12, 14, 16, 28, 30, 32, 34};

    private Guis() {
    }

    public static int[] interior(int size) {
        List<Integer> out = new ArrayList<>();
        for (int i = 9; i < size - 9; i++) {
            int col = i % 9;
            if (col != 0 && col != 8) {
                out.add(i);
            }
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    public static ItemStack named(Material m, String name, List<String> lore) {
        ItemStack s = new ItemStack(m);
        ItemMeta meta = s.getItemMeta();
        meta.setDisplayName(name);
        if (lore != null) {
            meta.setLore(lore);
        }
        s.setItemMeta(meta);
        return s;
    }

    public static void frame(Inventory inv) {
        ItemStack purple = named(Material.PURPLE_STAINED_GLASS_PANE, " ", null);
        ItemStack gold = named(Material.ORANGE_STAINED_GLASS_PANE, " ", null);
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            boolean edge = i < 9 || i >= size - 9 || i % 9 == 0 || i % 9 == 8;
            if (edge) {
                inv.setItem(i, (i + i / 9) % 2 == 0 ? purple : gold);
            }
        }
    }

    public static String title(String t) {
        return ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + t;
    }

    public static ItemStack crateItem(CrateDefinition d, int keys, boolean enabled, boolean sourceOn, String lock, CrateService.Rules rules) {
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GRAY + "Keys: " + ChatColor.YELLOW + keys);
        for (int i = 0; i < rules.earn().size(); i++) {
            lore.add(ChatColor.GRAY + (i == 0 ? "Earn: " : "  ") + ChatColor.WHITE + rules.earn().get(i));
        }
        lore.add(ChatColor.GRAY + "Limit: " + ChatColor.WHITE + rules.limit());
        if (lock != null) {
            lore.add(ChatColor.RED + lock);
        } else if (!enabled) {
            lore.add(ChatColor.RED + "Not available yet");
        } else if (!sourceOn) {
            lore.add(ChatColor.DARK_GRAY + "Key source not active yet");
        }
        lore.add("");
        lore.add(ChatColor.YELLOW + "Left-click: preview all odds");
        lore.add(enabled && lock == null ? ChatColor.YELLOW + "Right-click: open (uses 1 key)" : ChatColor.DARK_GRAY + "Cannot be opened right now");
        Material m = enabled && lock == null ? CrateIcons.of(d.id()) : Material.GRAY_DYE;
        ItemStack s = named(m, ChatColor.GOLD + "" + ChatColor.BOLD + d.name() + (d.highTier() ? ChatColor.LIGHT_PURPLE + " *" : ""), lore);
        return s;
    }

    public static ItemStack outcomeItem(Outcome o, int totalWeight) {
        ItemStack s = ItemFactory.icon(o);
        ItemMeta meta = s.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "Prize " + o.id() + ChatColor.GRAY + " - " + ChatColor.YELLOW
                + String.format("%.0f%%", 100.0 * o.weight() / totalWeight));
        List<String> lore = new ArrayList<>();
        for (String line : ItemFactory.describe(o)) {
            lore.add(ChatColor.WHITE + line);
        }
        meta.setLore(lore);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES, org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS,
                org.bukkit.inventory.ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        s.setItemMeta(meta);
        return s;
    }

    public static ItemStack claimItem(Claim c, String crateName) {
        ItemStack s = ItemFactory.icon(c.outcome());
        ItemMeta meta = s.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + crateName + ChatColor.GRAY + " reward");
        List<String> lore = new ArrayList<>();
        for (String line : ItemFactory.describe(c.outcome())) {
            lore.add(ChatColor.WHITE + line);
        }
        lore.add("");
        lore.add(ChatColor.YELLOW + "Click to receive");
        meta.setLore(lore);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES, org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS,
                org.bukkit.inventory.ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        s.setItemMeta(meta);
        return s;
    }

    public static ItemStack button(Material m, String name) {
        return named(m, name, null);
    }

    public static String bar(int value, int max) {
        int filled = max <= 0 ? 0 : (int) Math.round(10.0 * value / max);
        StringBuilder b = new StringBuilder(ChatColor.GREEN.toString());
        for (int i = 0; i < 10; i++) {
            if (i == filled) {
                b.append(ChatColor.DARK_GRAY);
            }
            b.append('|');
        }
        return b.toString() + ChatColor.GRAY + " " + value + "/" + max;
    }

    public static String plainPrefixStrip(String s) {
        return Msg.plain(s);
    }
}
