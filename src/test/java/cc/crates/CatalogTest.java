package cc.crates;

import static org.junit.jupiter.api.Assertions.*;

import cc.crates.api.RewardRealm;
import cc.crates.catalog.CatalogLoader;
import cc.crates.catalog.CatalogLoader.Catalog;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.IssuanceCap;
import cc.crates.catalog.ItemSpec;
import cc.crates.catalog.Outcome;
import cc.crates.catalog.RewardParser;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class CatalogTest {
    static final Catalog C = Kit.catalog();

    @Test
    void all43CratesAnd344Outcomes() {
        assertEquals(43, C.all().size());
        assertEquals(33, C.forRealm(RewardRealm.SURVIVAL).size());
        assertEquals(10, C.forRealm(RewardRealm.ONEBLOCK).size());
        assertEquals(30, C.forRealm(RewardRealm.SURVIVAL).stream().filter(d -> !d.seasonal()).count());
        assertEquals(Set.of("present", "frostfall", "santas"),
                new HashSet<>(C.forRealm(RewardRealm.SURVIVAL).stream().filter(CrateDefinition::seasonal).map(CrateDefinition::id).toList()));
        int outcomes = 0;
        for (CrateDefinition d : C.all().values()) {
            assertEquals(8, d.outcomes().size(), d.id());
            assertEquals(100, d.totalWeight(), d.id());
            outcomes += d.outcomes().size();
        }
        assertEquals(344, outcomes);
        assertNull(C.get("christmas"), "the old single christmas crate must not exist");
    }

    @Test
    void everyKeySourceDisabledAndOneBlockSeasonalDisabledByDefault() {
        for (CrateDefinition d : C.all().values()) {
            assertFalse(d.keySourceEnabledByDefault(), d.id());
            if (d.realm() == RewardRealm.ONEBLOCK || d.seasonal()) {
                assertFalse(d.enabledByDefault(), d.id());
            } else {
                assertTrue(d.enabledByDefault(), d.id());
            }
        }
    }

    @Test
    void highTierListMatchesCatalog() {
        Set<String> expected = Set.of("epic", "legendary", "mythic", "lifesteal", "champion", "monthly", "mystery",
                "inferno", "void", "nightmare", "treasure", "new_horizons");
        Set<String> actual = new HashSet<>();
        for (CrateDefinition d : C.all().values()) {
            if (d.highTier()) {
                actual.add(d.id());
            }
        }
        assertEquals(expected, actual);
    }

    @Test
    void capsParse() {
        assertEquals(new IssuanceCap(4, IssuanceCap.Unit.WEEK), C.get("common").cap());
        assertEquals(new IssuanceCap(1, IssuanceCap.Unit.MONTH), C.get("monthly").cap());
        assertEquals(new IssuanceCap(1, IssuanceCap.Unit.EVENT), C.get("event").cap());
        assertEquals(new IssuanceCap(1, IssuanceCap.Unit.SEASON), C.get("new_horizons").cap());
        assertEquals(new IssuanceCap(2, IssuanceCap.Unit.EVENT), C.get("santas").cap());
        assertEquals(new IssuanceCap(3, IssuanceCap.Unit.WEEK), C.get("present").cap());
        assertEquals(new IssuanceCap(2, IssuanceCap.Unit.WEEK), C.get("frostfall").cap());
        assertEquals(new IssuanceCap(1, IssuanceCap.Unit.LIFETIME), C.get("oneblock:starter").cap());
        assertEquals(new IssuanceCap(1, IssuanceCap.Unit.MILESTONE), C.get("oneblock:island_master").cap());
        assertThrows(IllegalArgumentException.class, () -> IssuanceCap.parse("lots"));
    }

    /** Every parsed item must be a real material/potion/enchantment, with valid levels (1.16.5 names, resolvable on 1.21.11). */
    @Test
    void everyRewardIsValidFor1165() {
        Map<String, Integer> known = RewardParser.knownEnchantments();
        for (CrateDefinition d : C.all().values()) {
            for (Outcome o : d.outcomes()) {
                for (ItemSpec s : o.items()) {
                    Material m = Material.valueOf(s.material());
                    assertTrue(m.isItem(), d.id() + "/" + o.id() + " " + s.material());
                    if (s.potionType() != null) {
                        // catalog keeps the 1.16 names (e.g. INSTANT_HEAL); Potions.resolve maps them to the 1.21.11 type
                        assertNotNull(cc.crates.bukkit.Potions.resolve(s.potionType(), s.upgraded()), s.potionType());
                        assertEquals(Material.POTION, m);
                    }
                    for (Map.Entry<String, Integer> e : s.enchants().entrySet()) {
                        assertTrue(known.containsKey(e.getKey()), e.getKey());
                        assertTrue(e.getValue() >= 1 && e.getValue() <= known.get(e.getKey()));
                    }
                    assertTrue(s.amount() >= 1 && s.amount() <= 64 * 2, d.id() + "/" + o.id());
                }
            }
        }
    }

    @Test
    void amountsAreExactlyTheCanonicalText() {
        List<ItemSpec> b = RewardParser.parse("2 Golden Apples + 4 Diamonds");
        assertEquals(2, b.size());
        assertEquals("GOLDEN_APPLE", b.get(0).material());
        assertEquals(2, b.get(0).amount());
        assertEquals("DIAMOND", b.get(1).material());
        assertEquals(4, b.get(1).amount());
        ItemSpec axe = RewardParser.parse("1 Diamond Axe (Sharpness III, Unbreaking II)").get(0);
        assertEquals(Map.of("sharpness", 3, "unbreaking", 2), axe.enchants());
        ItemSpec named = RewardParser.parse("1 Diamond Sword (Sharpness III, Unbreaking III, named County Champion)").get(0);
        assertEquals("County Champion", named.displayName());
        ItemSpec heal = RewardParser.parse("3 Healing Potions (Instant Health II)").get(0);
        assertTrue(heal.upgraded());
        assertEquals("INSTANT_HEAL", heal.potionType());
        assertEquals("ENCHANTED_BOOK", RewardParser.parse("1 Book (Mending)").get(0).material());
        assertEquals("christmas_collectible", RewardParser.parse("Christmas Collectible + 16 Cookies").get(0).special());
    }

    @Test
    void parserRejectsAnythingAmbiguous() {
        assertThrows(IllegalArgumentException.class, () -> RewardParser.parse("3 Unobtainium"));
        assertThrows(IllegalArgumentException.class, () -> RewardParser.parse("1 Diamond Sword (Sharpness IX)"));
        assertThrows(IllegalArgumentException.class, () -> RewardParser.parse("1 Strength Potion (8 min)"));
        assertThrows(IllegalArgumentException.class, () -> RewardParser.parse("Diamond"));
        assertThrows(IllegalArgumentException.class, () -> RewardParser.parse("2 Diamond Swords (Sharpness I)"));
    }

    @Test
    void catalogMatchesDeliveredV4PackageByteForByte() throws Exception {
        for (String f : List.of("crate_catalog.json", "oneblock_crate_catalog.json")) {
            byte[] a = getClass().getResourceAsStream("/catalog/" + f).readAllBytes();
            byte[] b = java.nio.file.Files.readAllBytes(java.nio.file.Path.of("reference/v4-package/" + f));
            assertArrayEquals(b, a, f + " drifted from the owner's V4 package");
        }
    }

    @Test
    void loaderRejectsBrokenOdds() {
        String bad = "{\"issuance_policy\":{\"high_tier_ids\":[]},\"crates\":[{\"id\":\"x\",\"name\":\"X\",\"realm\":\"survival\",\"enabled_by_default\":true,\"key_source_enabled_by_default\":false,\"issuance_cap\":\"1/week\",\"key_source\":\"k\",\"source_provider\":\"internal\",\"outcomes\":[{\"id\":\"01\",\"weight\":100,\"reward\":\"1 Diamond\"}]}]}";
        String empty = "{\"crates\":[]}";
        assertThrows(IllegalArgumentException.class, () -> CatalogLoader.load(new java.io.StringReader(bad), new java.io.StringReader(empty)));
    }
}
