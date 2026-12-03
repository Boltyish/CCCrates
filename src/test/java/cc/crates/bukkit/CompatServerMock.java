package cc.crates.bukkit;

import be.seeseemelk.mockbukkit.MockUnsafeValues;
import be.seeseemelk.mockbukkit.ServerMock;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import io.papermc.paper.inventory.ItemRarity;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainComponentSerializer;
import org.bukkit.Material;
import org.bukkit.UnsafeValues;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * TEST-ONLY shim. MockBukkit-v1.16 1.5.2 predates the final Paper 1.16.5 API (Adventure methods on UnsafeValues), so
 * building a PlayerJoinEvent fails with AbstractMethodError. This server mock supplies only the missing members; it
 * does not change any behavior of CCCrates code under test.
 */
public class CompatServerMock extends ServerMock {
    public CompatServerMock() {
        super();
        VanillaEnchantments.install();
    }

    private final UnsafeValues unsafe = new Compat();
    private final org.bukkit.inventory.ItemFactory items = new CompatItemFactory();

    @Override
    public org.bukkit.inventory.ItemFactory getItemFactory() {
        return items;
    }

    /**
     * MockBukkit 1.5.2 throws UnimplementedOperationException (which JUnit reports as SKIPPED) for a few materials that have
     * a special ItemMeta on a real server (MAP, TROPICAL_FISH_BUCKET). Fall back to generic metadata so tests still run.
     */
    static final class CompatItemFactory extends be.seeseemelk.mockbukkit.inventory.ItemFactoryMock {
        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta(Material material) {
            try {
                return super.getItemMeta(material);
            } catch (be.seeseemelk.mockbukkit.UnimplementedOperationException e) {
                return super.getItemMeta(Material.STONE);
            }
        }

        @Override
        public boolean isApplicable(org.bukkit.inventory.meta.ItemMeta meta, Material material) {
            try {
                return super.isApplicable(meta, material);
            } catch (be.seeseemelk.mockbukkit.UnimplementedOperationException e) {
                return true;
            }
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta asMetaFor(org.bukkit.inventory.meta.ItemMeta meta, Material material) {
            try {
                return super.asMetaFor(meta, material);
            } catch (be.seeseemelk.mockbukkit.UnimplementedOperationException e) {
                return meta;
            }
        }
    }

    @Override
    public UnsafeValues getUnsafe() {
        return unsafe;
    }

    private static final class Compat extends MockUnsafeValues {
        private final AtomicInteger entityIds = new AtomicInteger(1);

        public ComponentFlattener componentFlattener() {
            return ComponentFlattener.basic();
        }

        @SuppressWarnings("deprecation")
        public PlainComponentSerializer plainComponentSerializer() {
            return PlainComponentSerializer.plain();
        }

        public GsonComponentSerializer gsonComponentSerializer() {
            return GsonComponentSerializer.gson();
        }

        public GsonComponentSerializer colorDownsamplingGsonComponentSerializer() {
            return GsonComponentSerializer.colorDownsamplingGson();
        }

        public LegacyComponentSerializer legacyComponentSerializer() {
            return LegacyComponentSerializer.legacySection();
        }

        public void reportTimings() {
        }

        public String getTimingsServerName() {
            return "MockBukkit";
        }

        public boolean isSupportedApiVersion(String apiVersion) {
            return true;
        }

        public byte[] serializeItem(ItemStack item) {
            throw new UnsupportedOperationException();
        }

        public ItemStack deserializeItem(byte[] data) {
            throw new UnsupportedOperationException();
        }

        public String getTranslationKey(Material mat) {
            return "";
        }

        public String getTranslationKey(Block block) {
            return "";
        }

        public String getTranslationKey(EntityType type) {
            return "";
        }

        public String getTranslationKey(ItemStack stack) {
            return "";
        }

        public int nextEntityId() {
            return entityIds.getAndIncrement();
        }

        public ItemRarity getItemRarity(Material material) {
            return ItemRarity.COMMON;
        }

        public ItemRarity getItemStackRarity(ItemStack itemStack) {
            return ItemRarity.COMMON;
        }

        public boolean isValidRepairItemStack(ItemStack itemToBeRepaired, ItemStack repairMaterial) {
            return false;
        }

        public Multimap<Attribute, AttributeModifier> getItemAttributes(Material material, EquipmentSlot equipmentSlot) {
            return ImmutableMultimap.of();
        }

        public int getProtocolVersion() {
            return 754;
        }
    }
}
