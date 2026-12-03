package cc.crates.integration;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only look at a legacy CrazyCrates data folder. Reports counts only (crate files, crate names, key totals):
 * no player names, UUIDs or IPs are printed, nothing is imported, nothing is written. Old seasonal keys are never
 * relabelled. Any migration of balances is a separate owner-approved decision.
 */
public final class CrazyCratesScanner {
    public record Report(boolean folderFound, int crateFiles, List<String> crateNames, int playersWithKeys,
                         Map<String, Integer> keyTotalsByCrate, List<String> notes) {
        public List<String> lines() {
            List<String> out = new ArrayList<>();
            if (!folderFound) {
                out.add("No CrazyCrates folder found - nothing to migrate.");
                return out;
            }
            out.add("Crate definition files: " + crateFiles + " " + crateNames);
            out.add("Players holding keys: " + playersWithKeys);
            out.add("Key totals by crate: " + keyTotalsByCrate);
            out.addAll(notes);
            return out;
        }
    }

    private CrazyCratesScanner() {
    }

    public static Report scan(File folder) {
        List<String> notes = new ArrayList<>();
        if (folder == null || !folder.isDirectory()) {
            return new Report(false, 0, List.of(), 0, Map.of(), notes);
        }
        List<String> crateNames = new ArrayList<>();
        File crates = new File(folder, "Crates");
        File[] files = crates.listFiles((d, n) -> n.endsWith(".yml"));
        if (files != null) {
            for (File f : files) {
                crateNames.add(f.getName().substring(0, f.getName().length() - 4));
            }
        }
        java.util.Collections.sort(crateNames);
        Map<String, Integer> totals = new TreeMap<>();
        int players = 0;
        File data = new File(folder, "data.yml");
        if (data.isFile()) {
            try {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(data);
                ConfigurationSection ps = y.getConfigurationSection("Players");
                if (ps != null) {
                    for (String uuid : ps.getKeys(false)) {
                        ConfigurationSection p = ps.getConfigurationSection(uuid);
                        if (p == null) {
                            continue;
                        }
                        boolean any = false;
                        for (String crate : p.getKeys(false)) {
                            if (p.isInt(crate) && p.getInt(crate) > 0) {
                                totals.merge(crate, p.getInt(crate), Integer::sum);
                                any = true;
                            }
                        }
                        if (any) {
                            players++;
                        }
                    }
                }
            } catch (RuntimeException e) {
                notes.add("data.yml could not be read (" + e.getClass().getSimpleName() + ").");
            }
        } else {
            notes.add("No data.yml: no stored key balances.");
        }
        if (totals.keySet().stream().anyMatch(n -> n.equalsIgnoreCase("christmas"))) {
            notes.add("Old 'christmas' keys exist; they are NOT relabelled as present/frostfall/santas. Owner decision required.");
        }
        notes.add("Report only. Nothing was imported or changed.");
        return new Report(true, files == null ? 0 : files.length, crateNames, players, totals, notes);
    }
}
