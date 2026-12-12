package cc.crates.bukkit;

import org.bukkit.Material;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.exception.UnimplementedOperationException;
import org.mockbukkit.mockbukkit.inventory.ItemFactoryMock;

/**
 * TEST-ONLY shim over MockBukkit 4 (built for Paper 1.21.11). It supplies only what MockBukkit leaves unimplemented and
 * does not change any behavior of CCCrates code under test. (The 1.16 version also patched UnsafeValues and enchantment
 * levels; MockBukkit 4 has both.)
 */
public class CompatServerMock extends ServerMock {
    private final org.bukkit.inventory.ItemFactory items = new CompatItemFactory();

    @Override
    public org.bukkit.inventory.ItemFactory getItemFactory() {
        return items;
    }

    /**
     * MockBukkit throws UnimplementedOperationException (which JUnit reports as SKIPPED) for a few materials that have a
     * special ItemMeta on a real server. Fall back to generic metadata so tests still run.
     */
    static final class CompatItemFactory extends ItemFactoryMock {
        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta(Material material) {
            try {
                return super.getItemMeta(material);
            } catch (UnimplementedOperationException e) {
                return super.getItemMeta(Material.STONE);
            }
        }

        @Override
        public boolean isApplicable(org.bukkit.inventory.meta.ItemMeta meta, Material material) {
            try {
                return super.isApplicable(meta, material);
            } catch (UnimplementedOperationException e) {
                return true;
            }
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta asMetaFor(org.bukkit.inventory.meta.ItemMeta meta, Material material) {
            try {
                return super.asMetaFor(meta, material);
            } catch (UnimplementedOperationException e) {
                return meta;
            }
        }
    }
}
