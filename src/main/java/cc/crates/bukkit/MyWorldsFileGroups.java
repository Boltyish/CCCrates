package cc.crates.bukkit;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads MyWorlds' own {@code inventories.yml} read-only (entries like {@code inv6: {folder: world, worlds: [...]}}).
 * The group id is the entry's {@code folder}. A world listed in more than one entry is ambiguous and resolves to empty.
 * The file is re-read whenever its modification time changes so a changed inventory layout is noticed.
 */
public final class MyWorldsFileGroups implements GroupAdapter {
    private final File file;
    private long mtime = -1;
    private long length = -1;
    private Map<String, String> byWorld = Map.of();
    private String status = "not loaded";

    public MyWorldsFileGroups(File file) {
        this.file = file;
    }

    private synchronized void refresh() {
        if (!file.isFile()) {
            byWorld = Map.of();
            status = "inventories.yml not found";
            mtime = -1;
            return;
        }
        if (file.lastModified() == mtime && file.length() == length) {
            return;
        }
        Map<String, String> map = new HashMap<>();
        java.util.Set<String> ambiguous = new java.util.HashSet<>();
        try {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
            for (String key : y.getKeys(false)) {
                ConfigurationSection s = y.getConfigurationSection(key);
                if (s == null) {
                    continue;
                }
                String folder = s.getString("folder");
                List<String> worlds = s.getStringList("worlds");
                if (folder == null || folder.isBlank()) {
                    continue;
                }
                for (String w : worlds) {
                    String prior = map.put(w, folder);
                    if (prior != null && !prior.equals(folder)) {
                        ambiguous.add(w);
                    } else if (prior != null) {
                        ambiguous.add(w);
                    }
                }
            }
            for (String a : ambiguous) {
                map.remove(a);
            }
            byWorld = Map.copyOf(map);
            status = "ok (" + byWorld.size() + " worlds)";
        } catch (RuntimeException e) {
            byWorld = Map.of();
            status = "unreadable: " + e.getClass().getSimpleName();
        }
        mtime = file.lastModified();
        length = file.length();
    }

    @Override
    public synchronized Optional<String> groupOf(String worldName) {
        refresh();
        return Optional.ofNullable(byWorld.get(worldName));
    }

    @Override
    public synchronized String describe() {
        refresh();
        return "MYWORLDS_FILE " + status;
    }
}
