package cc.crates;

import cc.crates.catalog.CatalogLoader;
import cc.crates.catalog.CatalogLoader.Catalog;
import cc.crates.db.Database;
import cc.crates.service.CrateService;
import cc.crates.service.RandomSource;
import cc.crates.service.Settings;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;

/** Shared test fixtures: real catalogs, real default config, in-memory SQLite, direct executor, controllable clock. */
public final class Kit {
    public static final class MutableClock extends Clock {
        private volatile Instant now;

        public MutableClock(Instant start) {
            this.now = start;
        }

        public void set(Instant i) {
            now = i;
        }

        public void advanceSeconds(long s) {
            now = now.plusSeconds(s);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    public final Catalog catalog = catalog();
    public final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T20:00:00Z")); // Wednesday
    public volatile Settings settings;
    public final Database db;
    public final CrateService service;

    public Kit() throws Exception {
        this(c -> { });
    }

    public Kit(Consumer<YamlConfiguration> tweak) throws Exception {
        this(tweak, RandomSource.secure());
    }

    public Kit(Consumer<YamlConfiguration> tweak, RandomSource random) throws Exception {
        this.settings = settings(tweak);
        this.db = Database.open(null, Runnable::run, null);
        this.service = new CrateService(db, catalog, () -> settings, clock, random);
    }

    public void reconfigure(Consumer<YamlConfiguration> tweak) {
        settings = settings(tweak);
    }

    public static YamlConfiguration defaultYaml() {
        try (InputStream in = Kit.class.getResourceAsStream("/config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Settings settings(Consumer<YamlConfiguration> tweak) {
        YamlConfiguration y = defaultYaml();
        tweak.accept(y);
        return Settings.parse(y);
    }

    public static Catalog catalog() {
        try (Reader s = new InputStreamReader(Kit.class.getResourceAsStream("/catalog/crate_catalog.json"), StandardCharsets.UTF_8);
             Reader o = new InputStreamReader(Kit.class.getResourceAsStream("/catalog/oneblock_crate_catalog.json"), StandardCharsets.UTF_8)) {
            return CatalogLoader.load(s, o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Enable a crate's key source in config. */
    public static Consumer<YamlConfiguration> enableSource(String... crateIds) {
        return y -> {
            for (String id : crateIds) {
                y.set("crates." + id + ".enabled", true);
                y.set("crates." + id + ".key-source-enabled", true);
            }
        };
    }
}
