package cc.crates.challenge;

import cc.crates.api.RewardRealm;
import cc.crates.api.spi.LifestealParticipation;
import cc.crates.bukkit.RealmService;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Settings;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.data.Ageable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionType;

/**
 * Automatic challenge tracking from real Paper 1.16.5 event semantics. Only verified, authenticated, settled Survival
 * activity counts (RealmService scope). Cancelled events are skipped (ignoreCancelled + MONITOR), player-placed ore is
 * remembered, spawner/egg/breeding/split mobs are marked ineligible, synthetic multi-break plugins credit only the
 * initiating block, and kills, shield blocks, teleports and placements are rate-limited. No invasive monitoring:
 * only counters and one-time area cells are stored.
 */
public final class ActivityListener implements Listener {
    private static final Set<Material> ORES = EnumSet.of(Material.COAL_ORE, Material.IRON_ORE, Material.GOLD_ORE,
            Material.DIAMOND_ORE, Material.EMERALD_ORE, Material.LAPIS_ORE, Material.REDSTONE_ORE, Material.NETHER_GOLD_ORE,
            Material.NETHER_QUARTZ_ORE, Material.ANCIENT_DEBRIS);
    private static final Set<Material> GOLD_ORES = EnumSet.of(Material.GOLD_ORE, Material.NETHER_GOLD_ORE);
    private static final Set<Material> SNOW_ICE = EnumSet.of(Material.SNOW_BLOCK, Material.ICE, Material.PACKED_ICE, Material.BLUE_ICE);
    private static final Set<Material> CROPS = EnumSet.of(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS,
            Material.NETHER_WART);
    private static final Set<Material> FRUITS = EnumSet.of(Material.PUMPKIN, Material.MELON);
    private static final Set<Material> NOT_BUILDING = EnumSet.of(Material.TNT, Material.BEDROCK, Material.SPAWNER, Material.FARMLAND,
            Material.TRAPPED_CHEST, Material.CHEST, Material.ENDER_CHEST, Material.BARREL, Material.SHULKER_BOX);
    private static final Set<CreatureSpawnEvent.SpawnReason> ARTIFICIAL = EnumSet.of(CreatureSpawnEvent.SpawnReason.SPAWNER,
            CreatureSpawnEvent.SpawnReason.SPAWNER_EGG, CreatureSpawnEvent.SpawnReason.CUSTOM, CreatureSpawnEvent.SpawnReason.COMMAND,
            CreatureSpawnEvent.SpawnReason.DISPENSE_EGG, CreatureSpawnEvent.SpawnReason.BREEDING, CreatureSpawnEvent.SpawnReason.SLIME_SPLIT,
            CreatureSpawnEvent.SpawnReason.BUILD_IRONGOLEM, CreatureSpawnEvent.SpawnReason.BUILD_SNOWMAN,
            CreatureSpawnEvent.SpawnReason.BUILD_WITHER, CreatureSpawnEvent.SpawnReason.CURED, CreatureSpawnEvent.SpawnReason.INFECTION,
            CreatureSpawnEvent.SpawnReason.DROWNED, CreatureSpawnEvent.SpawnReason.REINFORCEMENTS, CreatureSpawnEvent.SpawnReason.EGG);
    private static final Set<PotionType> NOT_COMPLETED_POTIONS = EnumSet.of(PotionType.WATER, PotionType.AWKWARD, PotionType.MUNDANE,
            PotionType.THICK);

    /** Per-account transient anti-abuse state (never persisted, dropped on quit). */
    private static final class State {
        long creditTick = -1;
        int creditedThisTick;
        final Deque<Long> kills = new ArrayDeque<>();
        long lastTeleportMillis;
        final Map<UUID, Long> shieldByAttacker = new HashMap<>();
    }

    private record PlacedKey(UUID world, int x, int y, int z) {
    }

    private record Pending(Scope scope, Material material, long atMillis, String worldName) {
    }

    private record Opener(UUID player, long atMillis) {
    }

    private final Plugin plugin;
    private final RealmService realms;
    private final ChallengeEngine engine;
    private final Supplier<Settings> settings;
    private final Supplier<LifestealParticipation> lifesteal;
    private final java.util.function.LongSupplier millis;
    private final java.util.function.LongSupplier ticks;
    private final java.util.function.BiConsumer<UUID, String> notifier;
    private final NamespacedKey ineligibleKey;
    private final Map<UUID, State> states = new ConcurrentHashMap<>();
    private final Map<PlacedKey, Pending> pendingPlacements = new ConcurrentHashMap<>();
    private final Map<PlacedKey, Opener> brewOpeners = new ConcurrentHashMap<>();

    public ActivityListener(Plugin plugin, RealmService realms, ChallengeEngine engine, Supplier<Settings> settings,
                            Supplier<LifestealParticipation> lifesteal, java.util.function.LongSupplier millis,
                            java.util.function.LongSupplier ticks, java.util.function.BiConsumer<UUID, String> notifier) {
        this.plugin = plugin;
        this.realms = realms;
        this.engine = engine;
        this.settings = settings;
        this.lifesteal = lifesteal;
        this.millis = millis;
        this.ticks = ticks;
        this.notifier = notifier;
        this.ineligibleKey = new NamespacedKey(plugin, "ineligible");
    }

    // ------------------------------------------------------------------------------------------ helpers

    private int cfg(String path, int def) {
        return settings.get().raw().getInt("challenges.anti-abuse." + path, def);
    }

    private Optional<Scope> trackable(Player p) {
        if (!settings.get().challengesEnabled()) {
            return Optional.empty();
        }
        return realms.scopeOf(p).filter(s -> s.realm() == RewardRealm.SURVIVAL);
    }

    private State state(Player p) {
        return states.computeIfAbsent(p.getUniqueId(), k -> new State());
    }

    /** Synthetic multi-break plugins fire one event per block; only the first per tick per account credits. */
    private boolean tickAllowance(Player p) {
        State st = state(p);
        long now = ticks.getAsLong();
        if (st.creditTick != now) {
            st.creditTick = now;
            st.creditedThisTick = 0;
        }
        if (st.creditedThisTick >= cfg("max-credited-per-tick", 1)) {
            return false;
        }
        st.creditedThisTick++;
        return true;
    }

    private void credit(Player p, Scope scope, Map<Metric, Integer> deltas) {
        UUID id = p.getUniqueId();
        engine.record(scope, deltas).thenAccept(done -> {
            for (String objective : done) {
                ObjectiveDef d = engine.config().objectives().get(objective);
                if (d != null) {
                    notifier.accept(id, "Challenge complete: " + d.name() + "! Open /challenges to redeem it.");
                }
            }
        }).exceptionally(t -> {
            plugin.getLogger().warning("Challenge record failed: " + t.getClass().getSimpleName());
            return null;
        });
    }

    private static Map<Metric, Integer> one(Metric... metrics) {
        Map<Metric, Integer> m = new EnumMap<>(Metric.class);
        for (Metric x : metrics) {
            m.merge(x, 1, Integer::sum);
        }
        return m;
    }

    // ------------------------------------------------------------------------------------------ blocks

    /** Placed ore, ice/snow blocks and pumpkins/melons are remembered even when tracking is off, so toggling is safe. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        Material m = b.getType();
        if (ORES.contains(m) || SNOW_ICE.contains(m) || FRUITS.contains(m)) {
            World w = b.getWorld();
            engine.markPlaced(w.getUID().toString(), b.getX(), b.getY(), b.getZ());
            return;
        }
        Player p = e.getPlayer();
        Optional<Scope> scope = trackable(p);
        if (scope.isEmpty() || !m.isBlock() || !m.isSolid() || NOT_BUILDING.contains(m)) {
            return;
        }
        pendingPlacements.put(new PlacedKey(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()),
                new Pending(scope.get(), m, millis.getAsLong(), b.getWorld().getName()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        Material m = b.getType();
        UUID world = b.getWorld().getUID();
        pendingPlacements.remove(new PlacedKey(world, b.getX(), b.getY(), b.getZ()));
        Player p = e.getPlayer();
        Optional<Scope> scope = trackable(p);
        if (scope.isEmpty()) {
            return;
        }
        Metric[] metrics;
        boolean checkPlaced;
        if (ORES.contains(m)) {
            metrics = GOLD_ORES.contains(m) ? new Metric[]{Metric.ORE_MINED, Metric.GOLD_ORE_MINED} : new Metric[]{Metric.ORE_MINED};
            checkPlaced = true;
        } else if (CROPS.contains(m)) {
            if (!(b.getBlockData() instanceof Ageable a) || a.getAge() < a.getMaximumAge()) {
                return;
            }
            metrics = new Metric[]{Metric.CROP_HARVESTED};
            checkPlaced = false;
        } else if (FRUITS.contains(m)) {
            metrics = new Metric[]{Metric.CROP_HARVESTED};
            checkPlaced = true;
        } else if (SNOW_ICE.contains(m)) {
            ItemStack tool = p.getInventory().getItemInMainHand();
            if (tool == null || tool.getType() == Material.AIR || tool.getEnchantmentLevel(Enchantment.SILK_TOUCH) < 1) {
                return; // not actually collected
            }
            metrics = new Metric[]{Metric.SNOW_ICE_COLLECTED};
            checkPlaced = true;
        } else {
            return;
        }
        if (!tickAllowance(p)) {
            return;
        }
        Scope s = scope.get();
        Map<Metric, Integer> deltas = one(metrics);
        if (!checkPlaced) {
            credit(p, s, deltas);
            return;
        }
        UUID id = p.getUniqueId();
        engine.consumePlacedMark(world.toString(), b.getX(), b.getY(), b.getZ()).thenAccept(placed -> {
            if (!placed) {
                Player online = Bukkit.getPlayer(id);
                if (online != null) {
                    credit(online, s, deltas);
                }
            }
        });
    }

    /** Called every second on the main thread: promote placements that stayed in place for the validation window. */
    public void validatePlacements() {
        long now = millis.getAsLong();
        long window = cfg("placement-validate-seconds", 300) * 1000L;
        Iterator<Map.Entry<PlacedKey, Pending>> it = pendingPlacements.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<PlacedKey, Pending> en = it.next();
            Pending pd = en.getValue();
            if (now - pd.atMillis() < window) {
                continue;
            }
            it.remove();
            PlacedKey k = en.getKey();
            World w = Bukkit.getWorld(k.world());
            if (w == null || !w.isChunkLoaded(k.x() >> 4, k.z() >> 4) || w.getBlockAt(k.x(), k.y(), k.z()).getType() != pd.material()) {
                continue;
            }
            engine.creditPlacementOnce(pd.scope(), k.world().toString(), k.x(), k.y(), k.z()).thenAccept(first -> {
                if (first) {
                    engine.record(pd.scope(), one(Metric.BLOCK_PLACED));
                }
            });
        }
    }

    public int pendingPlacementCount() {
        return pendingPlacements.size();
    }

    // ------------------------------------------------------------------------------------------ mobs

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (ARTIFICIAL.contains(e.getSpawnReason())) {
            e.getEntity().getPersistentDataContainer().set(ineligibleKey, PersistentDataType.BYTE, (byte) 1);
        }
    }

    private static boolean hostile(Entity e) {
        return e instanceof Monster || e instanceof Slime || e instanceof Ghast || e instanceof Phantom || e instanceof Shulker
                || e instanceof Hoglin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        Player killer = dead.getKiller();
        if (killer == null || !hostile(dead)) {
            return;
        }
        PersistentDataContainer pdc = dead.getPersistentDataContainer();
        if (pdc.has(ineligibleKey, PersistentDataType.BYTE)) {
            return;
        }
        Optional<Scope> scope = trackable(killer);
        if (scope.isEmpty()) {
            return;
        }
        State st = state(killer);
        long now = millis.getAsLong();
        while (!st.kills.isEmpty() && now - st.kills.peekFirst() > 60_000L) {
            st.kills.pollFirst();
        }
        if (st.kills.size() >= cfg("mob-kills-per-minute", 30)) {
            return;
        }
        st.kills.addLast(now);
        Map<Metric, Integer> deltas = one(Metric.HOSTILE_KILL);
        ItemStack held = killer.getInventory().getItemInMainHand();
        String type = held == null ? "AIR" : held.getType().name();
        if (type.endsWith("_SWORD")) {
            deltas.merge(Metric.KILL_SWORD, 1, Integer::sum);
        } else if (type.endsWith("_AXE")) {
            deltas.merge(Metric.KILL_AXE, 1, Integer::sum);
        }
        EntityDamageEvent last = dead.getLastDamageCause();
        boolean ranged = last instanceof EntityDamageByEntityEvent ed && ed.getDamager() instanceof Projectile pr
                && pr.getShooter() instanceof Player;
        if (ranged || type.equals("BOW") || type.equals("CROSSBOW")) {
            if (ranged) {
                deltas.merge(Metric.KILL_RANGED, 1, Integer::sum);
            }
        }
        World w = dead.getWorld();
        switch (w.getEnvironment()) {
            case NORMAL:
                long t = w.getTime();
                if (t >= 13000 && t < 23000) {
                    deltas.merge(Metric.KILL_NIGHT_OVERWORLD, 1, Integer::sum);
                }
                break;
            case NETHER:
                deltas.merge(Metric.KILL_NETHER, 1, Integer::sum);
                break;
            case THE_END:
                deltas.merge(Metric.KILL_END, 1, Integer::sum);
                break;
            default:
                break;
        }
        LifestealParticipation ls = lifesteal.get();
        if (ls != null && ls.isHealthy() && ls.isActiveParticipant(killer.getUniqueId())) {
            deltas.merge(Metric.KILL_LIFESTEAL, 1, Integer::sum);
        }
        credit(killer, scope.get(), deltas);
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onShield(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player p) || !p.isBlocking() || !e.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING)
                || e.getDamage(EntityDamageEvent.DamageModifier.BLOCKING) >= 0) {
            return;
        }
        Entity attacker = e.getDamager();
        if (attacker instanceof Projectile pr && pr.getShooter() instanceof Entity shooter) {
            attacker = shooter;
        }
        if (!hostile(attacker)) {
            return;
        }
        Optional<Scope> scope = trackable(p);
        if (scope.isEmpty()) {
            return;
        }
        State st = state(p);
        long now = ticks.getAsLong();
        Long last = st.shieldByAttacker.get(attacker.getUniqueId());
        if (last != null && now - last < cfg("shield-block-throttle-ticks", 40)) {
            return;
        }
        st.shieldByAttacker.put(attacker.getUniqueId(), now);
        if (st.shieldByAttacker.size() > 64) {
            st.shieldByAttacker.values().removeIf(v -> now - v > 400);
        }
        credit(p, scope.get(), one(Metric.SHIELD_BLOCK));
    }

    // ------------------------------------------------------------------------------------------ crafting-ish

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrewOpen(InventoryOpenEvent e) {
        if (e.getInventory().getHolder() instanceof BrewingStand bs && e.getPlayer() instanceof Player p) {
            Location l = bs.getLocation();
            brewOpeners.put(new PlacedKey(l.getWorld().getUID(), l.getBlockX(), l.getBlockY(), l.getBlockZ()),
                    new Opener(p.getUniqueId(), millis.getAsLong()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrew(BrewEvent e) {
        Location l = e.getBlock().getLocation();
        Opener o = brewOpeners.get(new PlacedKey(l.getWorld().getUID(), l.getBlockX(), l.getBlockY(), l.getBlockZ()));
        if (o == null || millis.getAsLong() - o.atMillis() > cfg("brew-credit-window-seconds", 300) * 1000L) {
            return;
        }
        Player p = Bukkit.getPlayer(o.player());
        if (p == null) {
            return;
        }
        Optional<Scope> scope = trackable(p);
        if (scope.isEmpty()) {
            return;
        }
        // BrewEvent (1.16.5) fires BEFORE the potions change: snapshot the three bottle slots now, compare next tick.
        String[] before = new String[3];
        for (int i = 0; i < 3; i++) {
            before[i] = potionKey(e.getContents().getItem(i));
        }
        Block stand = e.getBlock();
        Scope s = scope.get();
        UUID id = p.getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!(stand.getState() instanceof BrewingStand bs)) {
                return;
            }
            int completed = 0;
            for (int i = 0; i < 3; i++) {
                ItemStack now = bs.getInventory().getItem(i);
                String after = potionKey(now);
                if (!after.equals(before[i]) && completedPotion(now)) {
                    completed++;
                }
            }
            Player online = Bukkit.getPlayer(id);
            if (completed > 0 && online != null) {
                Map<Metric, Integer> d = new EnumMap<>(Metric.class);
                d.put(Metric.POTION_BREWED, completed);
                credit(online, s, d);
            }
        });
    }

    private static String potionKey(ItemStack i) {
        if (i == null || i.getType() == Material.AIR) {
            return "-";
        }
        if (i.getItemMeta() instanceof PotionMeta pm) {
            // 1.20.5+: long/strong variants are distinct types, and an uncraftable potion has no base type (null).
            return i.getType() + ":" + pm.getBasePotionType();
        }
        return i.getType().name();
    }

    private static boolean completedPotion(ItemStack i) {
        return i != null && (i.getType() == Material.POTION || i.getType() == Material.SPLASH_POTION || i.getType() == Material.LINGERING_POTION)
                && i.getItemMeta() instanceof PotionMeta pm && pm.getBasePotionType() != null
                && !NOT_COMPLETED_POTIONS.contains(pm.getBasePotionType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent e) {
        if (e.getExpLevelCost() < 1) {
            return;
        }
        Player p = e.getEnchanter();
        trackable(p).ifPresent(scope -> credit(p, scope, one(Metric.ENCHANT_TABLE)));
    }

    // ------------------------------------------------------------------------------------------ exploration

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        state(e.getPlayer()).lastTeleportMillis = millis.getAsLong();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || ((from.getBlockX() >> 4) == (to.getBlockX() >> 4) && (from.getBlockZ() >> 4) == (to.getBlockZ() >> 4))) {
            return;
        }
        Player p = e.getPlayer();
        if (p.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        Optional<Scope> scope = trackable(p);
        if (scope.isEmpty()) {
            return;
        }
        State st = state(p);
        if (millis.getAsLong() - st.lastTeleportMillis < cfg("teleport-grace-seconds", 5) * 1000L) {
            return;
        }
        World w = to.getWorld();
        Location spawn = w.getSpawnLocation();
        int radius = cfg("spawn-protection-radius", 200);
        if (w.getEnvironment() == World.Environment.NORMAL && spawn.distanceSquared(to) < (double) radius * radius) {
            return;
        }
        int size = Math.max(1, cfg("exploration-area-chunks", 4));
        int ax = Math.floorDiv(to.getBlockX() >> 4, size);
        int az = Math.floorDiv(to.getBlockZ() >> 4, size);
        boolean snowy = false;
        String biome = w.getBiome(to.getBlockX(), to.getBlockY(), to.getBlockZ()).name();
        // Owner decision D-8: the 1.18 snow-covered biomes GROVE and JAGGED_PEAKS count too (SNOWY_SLOPES and
        // FROZEN_PEAKS already match by name).
        if (biome.contains("SNOW") || biome.contains("FROZEN") || biome.contains("ICE")
                || biome.equals("GROVE") || biome.equals("JAGGED_PEAKS")) {
            snowy = true;
        }
        final boolean snowyFinal = snowy;
        final World.Environment env = w.getEnvironment();
        Scope s = scope.get();
        UUID id = p.getUniqueId();
        engine.markArea(s, w.getUID().toString(), ax, az).thenAccept(first -> {
            if (!first) {
                return;
            }
            Map<Metric, Integer> d = one(Metric.CHUNK_DISCOVERED);
            if (env == World.Environment.NETHER) {
                d.merge(Metric.CHUNK_DISCOVERED_NETHER, 1, Integer::sum);
            } else if (env == World.Environment.THE_END) {
                d.merge(Metric.CHUNK_DISCOVERED_END, 1, Integer::sum);
            }
            if (snowyFinal) {
                d.merge(Metric.CHUNK_DISCOVERED_SNOWY, 1, Integer::sum);
            }
            Player online = Bukkit.getPlayer(id);
            if (online != null) {
                credit(online, s, d);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        states.remove(e.getPlayer().getUniqueId());
    }
}
