package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mockbukkit.mockbukkit.entity.PlayerMock;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.ItemSpec;
import cc.crates.catalog.Outcome;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Every one of the 344 catalog outcomes must turn into real, valid 1.16.5 items. */
class ItemFactoryTest {
    private BukkitKit k;

    @BeforeEach
    void up() throws Exception {
        k = new BukkitKit();
    }

    @AfterEach
    void down() {
        k.close();
    }

    private List<Outcome> allOutcomes() {
        List<Outcome> all = new ArrayList<>();
        for (CrateDefinition d : k.kit.catalog.all().values()) {
            all.addAll(d.outcomes());
        }
        return all;
    }

    @Test
    void allOutcomesBuildWithCorrectAmountsAndStackSizes() {
        List<Outcome> all = allOutcomes();
        assertEquals(344, all.size());
        for (Outcome o : all) {
            List<ItemStack> stacks = ItemFactory.create(o);
            assertFalse(stacks.isEmpty(), o.id());
            int expected = o.items().stream().mapToInt(ItemSpec::amount).sum();
            int actual = stacks.stream().mapToInt(ItemStack::getAmount).sum();
            assertEquals(expected, actual, "amount for outcome " + o.id());
            for (ItemStack s : stacks) {
                assertTrue(s.getAmount() >= 1 && s.getAmount() <= Math.max(1, s.getMaxStackSize()), "stack size " + s.getType());
            }
        }
    }

    @Test
    void enchantsAndPotionsAreAppliedExactlyAsListed() {
        int enchanted = 0;
        int potions = 0;
        for (Outcome o : allOutcomes()) {
            for (ItemSpec spec : o.items()) {
                if (spec.special() != null) {
                    continue;
                }
                ItemStack s = ItemFactory.create(spec).get(0);
                for (var e : spec.enchants().entrySet()) {
                    Enchantment en = Enchantment.getByKey(org.bukkit.NamespacedKey.minecraft(e.getKey()));
                    assertNotNull(en, e.getKey());
                    assertTrue(e.getValue() >= 1 && e.getValue() <= VanillaEnchantments.MAX.get(e.getKey()),
                            "vanilla level range: " + spec.material() + " " + e.getKey() + " " + e.getValue());
                    assertTrue(VanillaEnchantments.applicable(e.getKey(), Material.valueOf(spec.material()),
                            spec.material().equals("ENCHANTED_BOOK")),
                            "vanilla-applicable: " + spec.material() + " " + e.getKey());
                    if (s.getItemMeta() instanceof EnchantmentStorageMeta esm) {
                        assertEquals(e.getValue(), esm.getStoredEnchantLevel(en), spec.material() + " " + e.getKey());
                    } else {
                        assertEquals(e.getValue(), s.getItemMeta().getEnchantLevel(en), spec.material() + " " + e.getKey());
                    }
                    enchanted++;
                }
                if (spec.potionType() != null) {
                    PotionMeta pm = (PotionMeta) s.getItemMeta();
                    // 1.20.5+ folds "upgraded" into STRONG_* types and renamed some (INSTANT_HEAL -> HEALING)
                    assertEquals(Potions.resolve(spec.potionType(), spec.upgraded()), pm.getBasePotionType(), spec.potionType());
                    potions++;
                }
            }
        }
        assertTrue(enchanted > 20, "catalog really exercises enchantments: " + enchanted);
        assertTrue(potions > 5, "catalog really exercises potions: " + potions);
    }

    @Test
    void christmasCollectibleIsMarkedAndNotAVanillaItemClaim() {
        boolean seen = false;
        for (Outcome o : allOutcomes()) {
            for (ItemSpec spec : o.items()) {
                if (spec.special() != null) {
                    ItemStack s = ItemFactory.create(spec).get(0);
                    assertTrue(s.getItemMeta().getDisplayName().contains("Christmas Collectible"));
                    seen = true;
                }
            }
        }
        assertTrue(seen);
    }

    @Test
    void hasRoomIsExactAboutStacksAndSlots() {
        PlayerMock p = k.player("Alex", k.survival);
        List<ItemStack> need = List.of(new ItemStack(Material.DIAMOND, 64), new ItemStack(Material.DIAMOND, 64));
        assertTrue(ItemFactory.hasRoom(p.getInventory(), need));
        for (int i = 0; i < 35; i++) {
            p.getInventory().setItem(i, new ItemStack(Material.DIRT, 64));
        }
        assertFalse(ItemFactory.hasRoom(p.getInventory(), need), "only one free slot for two stacks");
        assertTrue(ItemFactory.hasRoom(p.getInventory(), List.of(new ItemStack(Material.DIAMOND, 64))));
        p.getInventory().setItem(35, new ItemStack(Material.EMERALD, 60));
        assertTrue(ItemFactory.hasRoom(p.getInventory(), List.of(new ItemStack(Material.EMERALD, 4))), "tops up an existing stack");
        assertFalse(ItemFactory.hasRoom(p.getInventory(), List.of(new ItemStack(Material.EMERALD, 5))));
        // armor/offhand slots never count as room
        assertFalse(ItemFactory.hasRoom(p.getInventory(), List.of(new ItemStack(Material.DIAMOND, 1))));
    }

    @Test
    void everyOutcomeFitsAnEmptyInventory() {
        PlayerMock p = k.player("Alex", k.survival);
        for (Outcome o : allOutcomes()) {
            assertTrue(ItemFactory.hasRoom(p.getInventory(), ItemFactory.create(o)), o.id());
        }
    }

    @Test
    void describeNeverThrowsAndIsNotEmpty() {
        for (Outcome o : allOutcomes()) {
            assertFalse(ItemFactory.describe(o).isEmpty(), o.id());
            assertNotNull(ItemFactory.icon(o));
        }
    }

    @Test
    void crateItemShowsHowItsKeysAreEarnedAndLimited() throws Exception {
        cc.crates.catalog.CrateDefinition vote = new cc.crates.Kit().service.catalog().get("vote");
        java.util.List<String> lore = cc.crates.gui.Guis.crateItem(vote, 2, true, true, null, new cc.crates.service.CrateService.Rules(
                java.util.List.of("1 key for every vote on every site: /vote", "Vote 7 days in a row"), "none for these")).getItemMeta().getLore()
                .stream().map(org.bukkit.ChatColor::stripColor).toList();
        assertEquals(java.util.List.of("Keys: 2", "Earn: 1 key for every vote on every site: /vote", "  Vote 7 days in a row", "Limit: none for these"), lore.subList(0, 4));
    }
}
