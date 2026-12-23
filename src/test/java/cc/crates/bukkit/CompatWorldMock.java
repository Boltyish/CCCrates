package cc.crates.bukkit;

import org.mockbukkit.mockbukkit.world.WorldMock;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.block.Biome;

/** TEST-ONLY: WorldMock lacks getBiome and reports chunks as unloaded; real worlds provide both. */
public class CompatWorldMock extends WorldMock {
    public volatile Biome biome = Biome.PLAINS;
    private final Set<Long> unloaded = ConcurrentHashMap.newKeySet();

    @Override
    public Biome getBiome(int x, int z) {
        return biome;
    }

    @Override
    public Biome getBiome(int x, int y, int z) {
        return biome;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return !unloaded.contains(key(x, z));
    }

    public void markChunkUnloaded(int x, int z) {
        unloaded.add(key(x, z));
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }
}
