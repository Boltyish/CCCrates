package cc.crates.service;

import cc.crates.api.RewardRealm;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;

/** Immutable, defensively parsed view of config.yml. Invalid values fall back to the safest option and are reported in {@link #warnings()}. */
public final class Settings {
    public record WorldRef(String name, UUID uuid) {
    }

    public record RealmSettings(boolean enabled, boolean isolationVerified, String inventoryGroup, List<WorldRef> worlds) {
    }

    /** {@code separateWeeklyCap}: 0 = this producer shares the normal caps; otherwise its keys per crate and Pacific week, apart from every other source. */
    public record ProducerSettings(String name, boolean enabled, int minApiVersion, Set<RewardRealm> realms, Set<String> crates,
                                   int separateWeeklyCap) {
        public boolean allowsCrate(String crateId) {
            for (String c : crates) {
                if (c.equals(crateId) || (c.endsWith("*") && crateId.startsWith(c.substring(0, c.length() - 1)))) {
                    return true;
                }
            }
            return false;
        }
    }

    public record EventWindow(String id, boolean enabled, LocalDate start, LocalDate endInclusive) {
        public boolean contains(Instant now) {
            if (!enabled || start == null || endInclusive == null) {
                return false;
            }
            LocalDate today = cc.crates.util.PacificTime.today(now);
            return !today.isBefore(start) && !today.isAfter(endInclusive);
        }
    }

    public record CrateOverride(Boolean enabled, Boolean keySourceEnabled) {
    }

    public record Caps(int survivalWeeklyAggregate, int survivalWeeklyHighTier, int oneblockWeeklyOrdinary,
                       Set<String> oneblockOrdinaryCrates, boolean allowAdminOverride) {
    }

    private final Map<RewardRealm, RealmSettings> realms;
    private final List<String> guardedWorlds;
    private final int settleTicks;
    private final String authProvider;
    private final String authPlugin;
    private final String groupProvider;
    private final String groupFile;
    private final Caps caps;
    private final Map<String, CrateOverride> crates;
    private final Map<String, ProducerSettings> producers;
    private final Map<String, EventWindow> events;
    private final boolean guaranteedOption;
    private final boolean challengesEnabled;
    private final Map<String, String> phaseAliases;
    private final List<String> phaseOrder;
    private final Map<String, String> itemPhaseRequirements;
    private final ConfigurationSection raw;
    private final List<String> warnings;

    private Settings(Builder b) {
        this.realms = Collections.unmodifiableMap(b.realms);
        this.guardedWorlds = List.copyOf(b.guarded);
        this.settleTicks = b.settleTicks;
        this.authProvider = b.authProvider;
        this.authPlugin = b.authPlugin;
        this.groupProvider = b.groupProvider;
        this.groupFile = b.groupFile;
        this.caps = b.caps;
        this.crates = Collections.unmodifiableMap(b.crates);
        this.producers = Collections.unmodifiableMap(b.producers);
        this.events = Collections.unmodifiableMap(b.events);
        this.guaranteedOption = b.guaranteed;
        this.challengesEnabled = b.challenges;
        this.phaseAliases = Collections.unmodifiableMap(b.phaseAliases);
        this.phaseOrder = List.copyOf(b.phaseOrder);
        this.itemPhaseRequirements = Collections.unmodifiableMap(b.itemPhase);
        this.raw = b.raw;
        this.warnings = List.copyOf(b.warnings);
    }

    private static final class Builder {
        Map<RewardRealm, RealmSettings> realms = new EnumMap<>(RewardRealm.class);
        List<String> guarded = new ArrayList<>();
        int settleTicks = 20;
        String authProvider = "OPENLOGIN";
        String authPlugin = "plsjstlogin";
        String groupProvider = "MYWORLDS_FILE";
        String groupFile = "plugins/My_Worlds/inventories.yml";
        Caps caps;
        Map<String, CrateOverride> crates = new LinkedHashMap<>();
        Map<String, ProducerSettings> producers = new LinkedHashMap<>();
        Map<String, EventWindow> events = new LinkedHashMap<>();
        boolean guaranteed;
        boolean challenges;
        Map<String, String> phaseAliases = new LinkedHashMap<>();
        List<String> phaseOrder = new ArrayList<>();
        Map<String, String> itemPhase = new LinkedHashMap<>();
        ConfigurationSection raw;
        List<String> warnings = new ArrayList<>();
    }

    public static Settings parse(ConfigurationSection c) {
        Builder b = new Builder();
        b.raw = c;
        for (RewardRealm r : RewardRealm.values()) {
            ConfigurationSection s = c.getConfigurationSection("realms." + r.id());
            if (s == null) {
                b.realms.put(r, new RealmSettings(false, false, "", List.of()));
                continue;
            }
            boolean enabled = s.getBoolean("enabled", false);
            boolean iso = s.getBoolean("isolation-verified", false);
            String group = s.getString("inventory-group", "");
            List<WorldRef> worlds = new ArrayList<>();
            for (Map<?, ?> m : s.getMapList("worlds")) {
                Object n = m.get("name");
                Object u = m.get("uuid");
                if (n == null || n.toString().isBlank()) {
                    b.warnings.add("realms." + r.id() + ".worlds entry without name ignored");
                    continue;
                }
                UUID uuid = null;
                if (u != null && !u.toString().isBlank()) {
                    try {
                        uuid = UUID.fromString(u.toString().trim());
                    } catch (IllegalArgumentException e) {
                        b.warnings.add("realms." + r.id() + ".worlds." + n + " has an invalid uuid; world stays unverified");
                    }
                }
                worlds.add(new WorldRef(n.toString().trim(), uuid));
            }
            if (r == RewardRealm.ONEBLOCK && enabled && !iso) {
                b.warnings.add("realms.oneblock.enabled requires isolation-verified: true; OneBlock stays locked");
                enabled = false;
            }
            b.realms.put(r, new RealmSettings(enabled, iso, group == null ? "" : group.trim(), worlds));
        }
        b.guarded.addAll(c.getStringList("guarded-worlds"));
        b.settleTicks = Math.max(0, Math.min(400, c.getInt("transition.settle-ticks", 20)));
        b.authProvider = c.getString("auth.provider", "OPENLOGIN").toUpperCase(Locale.ROOT);
        b.authPlugin = c.getString("auth.plugin-name", "plsjstlogin");
        b.groupProvider = c.getString("inventory-groups.provider", "MYWORLDS_FILE").toUpperCase(Locale.ROOT);
        b.groupFile = c.getString("inventory-groups.file", "plugins/My_Worlds/inventories.yml");
        b.caps = new Caps(positive(c, "caps.survival-weekly-aggregate", 5, b),
                positive(c, "caps.survival-weekly-high-tier", 1, b),
                positive(c, "caps.oneblock-weekly-ordinary", 1, b),
                new LinkedHashSet<>(c.getStringList("caps.oneblock-ordinary-crates")),
                c.getBoolean("caps.allow-admin-override", false));
        ConfigurationSection cs = c.getConfigurationSection("crates");
        if (cs != null) {
            for (String id : cs.getKeys(false)) {
                ConfigurationSection s = cs.getConfigurationSection(id);
                if (s != null) {
                    b.crates.put(id, new CrateOverride(s.isSet("enabled") ? s.getBoolean("enabled") : null,
                            s.isSet("key-source-enabled") ? s.getBoolean("key-source-enabled") : null));
                }
            }
        }
        ConfigurationSection ps = c.getConfigurationSection("producers");
        if (ps != null) {
            for (String name : ps.getKeys(false)) {
                ConfigurationSection s = ps.getConfigurationSection(name);
                if (s == null) {
                    continue;
                }
                Set<RewardRealm> realms = new LinkedHashSet<>();
                for (String r : s.getStringList("realms")) {
                    Optional<RewardRealm> pr = RewardRealm.parse(r);
                    if (pr.isPresent()) {
                        realms.add(pr.get());
                    } else {
                        b.warnings.add("producers." + name + " has unknown realm '" + r + "' (ignored)");
                    }
                }
                b.producers.put(name, new ProducerSettings(name, s.getBoolean("enabled", false),
                        Math.max(1, s.getInt("min-api-version", 1)), realms, new LinkedHashSet<>(s.getStringList("crates")),
                        separateCap(s, name, b)));
            }
        }
        ConfigurationSection es = c.getConfigurationSection("events");
        if (es != null) {
            for (String id : es.getKeys(false)) {
                ConfigurationSection s = es.getConfigurationSection(id);
                if (s == null) {
                    continue;
                }
                LocalDate start = date(s.getString("start"), b, id);
                LocalDate end = date(s.getString("end"), b, id);
                boolean en = s.getBoolean("enabled", false) && start != null && end != null && !end.isBefore(start);
                b.events.put(id, new EventWindow(id, en, start, end));
            }
        }
        b.guaranteed = c.getBoolean("selection.guaranteed-option", false);
        b.challenges = c.getBoolean("challenges.enabled", false);
        ConfigurationSection pa = c.getConfigurationSection("oneblock.phases");
        if (pa != null) {
            for (String k : pa.getKeys(false)) {
                b.phaseAliases.put(k, pa.getString(k, ""));
            }
        }
        b.phaseOrder.addAll(c.getStringList("oneblock.phase-order"));
        ConfigurationSection ip = c.getConfigurationSection("oneblock.item-phase-requirements");
        if (ip != null) {
            for (String k : ip.getKeys(false)) {
                b.itemPhase.put(k.toUpperCase(Locale.ROOT), ip.getString(k, ""));
            }
        }
        return new Settings(b);
    }

    /** Anything but a sensible whole number falls back to 0, the normal (stricter) shared caps. */
    private static int separateCap(ConfigurationSection s, String producer, Builder b) {
        if (!s.isSet("separate-weekly-cap")) {
            return 0;
        }
        int v = s.isInt("separate-weekly-cap") ? s.getInt("separate-weekly-cap") : 0;
        if (v < 1 || v > 100) {
            b.warnings.add("producers." + producer + ".separate-weekly-cap must be 1..100; using the shared caps");
            return 0;
        }
        return v;
    }

    private static int positive(ConfigurationSection c, String path, int def, Builder b) {
        int v = c.getInt(path, def);
        if (v < 1) {
            b.warnings.add(path + " must be >= 1; using " + def);
            return def;
        }
        return v;
    }

    private static LocalDate date(String s, Builder b, String id) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException e) {
            b.warnings.add("events." + id + " has an invalid date '" + s + "'; event stays disabled");
            return null;
        }
    }

    public RealmSettings realm(RewardRealm r) {
        return realms.get(r);
    }

    public List<String> guardedWorlds() {
        return guardedWorlds;
    }

    public int settleTicks() {
        return settleTicks;
    }

    public String authProvider() {
        return authProvider;
    }

    public String authPlugin() {
        return authPlugin;
    }

    public String groupProvider() {
        return groupProvider;
    }

    public String groupFile() {
        return groupFile;
    }

    public Caps caps() {
        return caps;
    }

    public Optional<CrateOverride> crateOverride(String id) {
        return Optional.ofNullable(crates.get(id));
    }

    public Optional<ProducerSettings> producer(String name) {
        return Optional.ofNullable(producers.get(name));
    }

    public Map<String, ProducerSettings> producers() {
        return producers;
    }

    public Optional<EventWindow> event(String id) {
        return Optional.ofNullable(events.get(id));
    }

    public Map<String, EventWindow> events() {
        return events;
    }

    public boolean guaranteedOption() {
        return guaranteedOption;
    }

    public boolean challengesEnabled() {
        return challengesEnabled;
    }

    public Map<String, String> phaseAliases() {
        return phaseAliases;
    }

    public List<String> phaseOrder() {
        return phaseOrder;
    }

    public Map<String, String> itemPhaseRequirements() {
        return itemPhaseRequirements;
    }

    public ConfigurationSection raw() {
        return raw;
    }

    public List<String> warnings() {
        return warnings;
    }
}
