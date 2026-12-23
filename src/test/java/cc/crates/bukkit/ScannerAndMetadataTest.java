package cc.crates.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.crates.integration.CrazyCratesScanner;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScannerAndMetadataTest {
    @TempDir
    Path tmp;

    @Test
    void scannerReportsCountsOnlyAndNeverLeaksPlayerIdentifiers() throws Exception {
        Files.createDirectories(tmp.resolve("Crates"));
        Files.writeString(tmp.resolve("Crates/Basic.yml"), "Crate:\n  CrateName: Basic\n");
        Files.writeString(tmp.resolve("Crates/Christmas.yml"), "Crate:\n  CrateName: Christmas\n");
        String uuid = "11111111-2222-3333-4444-555555555555";
        Files.writeString(tmp.resolve("data.yml"), "Players:\n  " + uuid + ":\n    name: SecretName\n    Basic: 3\n    Christmas: 2\n"
                + "  66666666-2222-3333-4444-555555555555:\n    Basic: 1\n  77777777-2222-3333-4444-555555555555:\n    Basic: 0\n");
        String before = tree();
        CrazyCratesScanner.Report r = CrazyCratesScanner.scan(tmp.toFile());
        assertTrue(r.folderFound());
        assertEquals(2, r.crateFiles());
        assertEquals(2, r.playersWithKeys());
        assertEquals(Map.of("Basic", 4, "Christmas", 2), r.keyTotalsByCrate());
        String all = String.join("\n", r.lines());
        assertFalse(all.contains(uuid) || all.contains("SecretName"), "no identifiers in the report");
        assertTrue(all.contains("NOT relabelled"), "old seasonal keys are never relabelled");
        assertTrue(all.contains("Nothing was imported"));
        assertEquals(before, tree(), "the scan is strictly read-only");
    }

    private String tree() throws Exception {
        try (var s = Files.walk(tmp)) {
            return s.sorted().map(p -> p + ":" + (Files.isRegularFile(p) ? p.toFile().length() + ":" + p.toFile().lastModified() : "dir"))
                    .collect(java.util.stream.Collectors.joining("|"));
        }
    }

    @Test
    void scannerHandlesMissingOrBrokenFolders() throws Exception {
        assertFalse(CrazyCratesScanner.scan(new File(tmp.toFile(), "nope")).folderFound());
        assertFalse(CrazyCratesScanner.scan(null).folderFound());
        Files.writeString(tmp.resolve("data.yml"), "Players: [unclosed");
        CrazyCratesScanner.Report r = CrazyCratesScanner.scan(tmp.toFile());
        assertTrue(r.folderFound());
        assertEquals(0, r.playersWithKeys());
    }

    @Test
    void pluginYmlDeclaresSafePermissionDefaults() throws Exception {
        org.mockbukkit.mockbukkit.MockBukkit.mock(new CompatServerMock());
        try (var in = getClass().getResourceAsStream("/plugin.yml")) {
            PluginDescriptionFile d = new PluginDescriptionFile(in);
            assertEquals("CCCrates", d.getName());
            assertEquals("1.0.2-mc1.21.11", d.getVersion());
            assertEquals("cc.crates.CCCratesPlugin", d.getMain());
            assertEquals("1.21.11", d.getAPIVersion());
            var perms = d.getPermissions();
            assertEquals(PermissionDefault.FALSE, perms.stream().filter(p -> p.getName().equals("cccrates.admin")).findFirst().orElseThrow().getDefault(),
                    "admin tools are not even OP by default");
            assertEquals(PermissionDefault.TRUE, perms.stream().filter(p -> p.getName().equals("cccrates.use")).findFirst().orElseThrow().getDefault());
            assertTrue(perms.stream().noneMatch(p -> p.getName().equals("cccrates.*") || p.getName().equals("*")), "no wildcard permission");
            assertTrue(d.getSoftDepend().containsAll(java.util.List.of("plsjstlogin", "CCRewards", "CCChristmas", "CCOneBlock", "CCUpdates")));
            assertTrue(d.getDepend().isEmpty(), "no hard dependency: missing plugins only lock features");
            assertTrue(d.getCommands().containsKey("crates") && d.getCommands().containsKey("challenges"));
            assertTrue(new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8).ready());
        } finally {
            org.mockbukkit.mockbukkit.MockBukkit.unmock();
        }
    }
}
