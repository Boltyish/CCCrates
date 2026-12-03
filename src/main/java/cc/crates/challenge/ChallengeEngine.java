package cc.crates.challenge;

import cc.crates.api.GrantResult;
import cc.crates.api.RewardRealm;
import cc.crates.db.Database;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.CrateService;
import cc.crates.service.CrateService.InternalGrant;
import cc.crates.service.ProducerManager;
import cc.crates.service.Settings;
import cc.crates.util.PacificTime;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Persistent weekly progress, completion entitlements and redemption. Counters reset by Pacific week key; every
 * completion carries exactly one redeemable entitlement that is consumed only when a key is actually minted
 * (capped or locked redemptions consume nothing). Overlap between distinct objectives is intentional; reuse of the
 * same completion for two claims is impossible (unique row + compare-and-set inside one transaction).
 */
public final class ChallengeEngine {
    public static final String WEEKLY_META = "__weekly_meta";
    public static final String MONTHLY_META = "__monthly_meta";

    public enum Status { GRANTED, ALREADY_CLAIMED, NOT_COMPLETED, NOT_ENOUGH, CAPPED, LOCKED }

    public record RedeemResult(Status status, String crateId, String detail) {
        public boolean granted() {
            return status == Status.GRANTED;
        }
    }

    public record ObjectiveView(ObjectiveDef def, int[][] progress, boolean completed, boolean claimed, String lockReason) {
    }

    public record ProgressionView(ObjectivesConfig.Progression def, int available, boolean keyAvailable, String lockReason) {
    }

    public record MetaView(String id, String crateId, String label, boolean ready, boolean claimed, String detail, String lockReason) {
    }

    public record Snapshot(String periodKey, Instant resetsAt, boolean active, List<ObjectiveView> objectives,
                           List<ProgressionView> progressions, List<MetaView> metas) {
    }

    private final Database db;
    private final ObjectivesConfig config;
    private final CrateService crates;
    private final ProducerManager producers;
    private final Supplier<Settings> settings;
    private final Clock clock;
    private final java.util.function.Predicate<String> providerOk;

    /** @param providerOk tells whether an optional provider requirement (e.g. "lifesteal") is currently satisfiable */
    public ChallengeEngine(Database db, ObjectivesConfig config, CrateService crates, ProducerManager producers,
                           Supplier<Settings> settings, Clock clock, java.util.function.Predicate<String> providerOk) {
        this.db = db;
        this.config = config;
        this.crates = crates;
        this.producers = producers;
        this.settings = settings;
        this.clock = clock;
        this.providerOk = providerOk;
    }

    public ObjectivesConfig config() {
        return config;
    }

    public boolean active(RewardRealm realm) {
        return realm == RewardRealm.SURVIVAL && settings.get().challengesEnabled();
    }

    // -------------------------------------------------------------------------------------- recording

    /** Add verified activity; returns ids of objectives completed by this call. */
    public CompletableFuture<List<String>> record(Scope scope, Map<Metric, Integer> deltas) {
        if (!active(scope.realm()) || deltas.isEmpty()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return db.submit(c -> recordTx(c, scope, deltas, clock.instant()));
    }

    List<String> recordTx(Connection c, Scope scope, Map<Metric, Integer> deltas, Instant now) throws SQLException {
        String period = PacificTime.weekKey(now);
        for (Map.Entry<Metric, Integer> e : deltas.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO ch_progress(realm,account,period_key,metric,count) VALUES(?,?,?,?,?) "
                            + "ON CONFLICT(realm,account,period_key,metric) DO UPDATE SET count=count+excluded.count")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                ps.setString(3, period);
                ps.setString(4, e.getKey().name());
                ps.setInt(5, e.getValue());
                ps.executeUpdate();
            }
        }
        Map<Metric, Integer> counters = counters(c, scope, period);
        List<String> done = new ArrayList<>();
        for (ObjectiveDef d : config.objectives().values()) {
            if (!d.enabled()) {
                continue;
            }
            boolean touched = false;
            for (Metric m : deltas.keySet()) {
                touched |= d.uses(m);
            }
            if (touched && satisfied(d, counters)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT OR IGNORE INTO ch_completion(realm,account,period_key,objective_id,completed_at,month_key) VALUES(?,?,?,?,?,?)")) {
                    ps.setString(1, scope.realm().id());
                    ps.setString(2, scope.account().toString());
                    ps.setString(3, period);
                    ps.setString(4, d.id());
                    ps.setLong(5, now.toEpochMilli());
                    ps.setString(6, PacificTime.monthKey(now));
                    if (ps.executeUpdate() == 1) {
                        done.add(d.id());
                    }
                }
            }
        }
        if (!done.isEmpty() && completedObjectiveIds(c, scope, period).size() >= config.weekly().distinct()) {
            insertCompletion(c, scope, period, WEEKLY_META, now);
        }
        return done;
    }

    private static boolean satisfied(ObjectiveDef d, Map<Metric, Integer> counters) {
        for (ObjectiveDef.Requirement r : d.requirements()) {
            if (counters.getOrDefault(r.metric(), 0) < r.target()) {
                return false;
            }
        }
        return true;
    }

    private static Map<Metric, Integer> counters(Connection c, Scope scope, String period) throws SQLException {
        Map<Metric, Integer> out = new EnumMap<>(Metric.class);
        try (PreparedStatement ps = c.prepareStatement("SELECT metric,count FROM ch_progress WHERE realm=? AND account=? AND period_key=?")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(Metric.valueOf(rs.getString(1)), rs.getInt(2));
                }
            }
        }
        return out;
    }

    private static boolean insertCompletion(Connection c, Scope scope, String period, String objective, Instant now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR IGNORE INTO ch_completion(realm,account,period_key,objective_id,completed_at,month_key) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, period);
            ps.setString(4, objective);
            ps.setLong(5, now.toEpochMilli());
            ps.setString(6, PacificTime.monthKey(now));
            return ps.executeUpdate() == 1;
        }
    }

    private static Set<String> completedObjectiveIds(Connection c, Scope scope, String period) throws SQLException {
        Set<String> out = new LinkedHashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT objective_id FROM ch_completion WHERE realm=? AND account=? AND period_key=? AND objective_id NOT LIKE '\\_\\_%' ESCAPE '\\' ORDER BY completed_at")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------------------- redemption

    /** Redeem a completed objective for its own crate's key. */
    public CompletableFuture<RedeemResult> redeemObjective(Scope scope, String objectiveId) {
        ObjectiveDef d = config.objectives().get(objectiveId);
        if (d == null || d.crateId() == null) {
            return CompletableFuture.completedFuture(new RedeemResult(Status.LOCKED, null, "Unknown objective"));
        }
        RedeemResult pre = lockCheck(scope, d);
        if (pre != null) {
            return CompletableFuture.completedFuture(pre);
        }
        return db.submit(c -> {
            Instant now = clock.instant();
            String period = PacificTime.weekKey(now);
            Boolean claimed = completionState(c, scope, period, d.id());
            if (claimed == null) {
                return new RedeemResult(Status.NOT_COMPLETED, d.crateId(), "Objective not completed this week");
            }
            if (claimed) {
                return new RedeemResult(Status.ALREADY_CLAIMED, d.crateId(), "Already redeemed this week");
            }
            GrantResult g = crates.grantInTx(c, new InternalGrant(scope.account(), scope.realm(), d.crateId(), 1, "internal",
                    "ch:" + period + ":" + d.id(), null, null, true, CrateService.KIND_GRANT), now);
            return finish(c, scope, period, List.of(d.id()), "direct:" + d.crateId(), d.crateId(), g, now);
        });
    }

    /** Redeem N distinct unclaimed completions of a tier for common/rare/epic/champion. */
    public CompletableFuture<RedeemResult> redeemProgression(Scope scope, String crateId) {
        ObjectivesConfig.Progression p = config.progressions().stream().filter(x -> x.crateId().equals(crateId)).findFirst().orElse(null);
        if (p == null) {
            return CompletableFuture.completedFuture(new RedeemResult(Status.LOCKED, crateId, "No progression recipe"));
        }
        RedeemResult pre = crateLock(scope, crateId);
        if (pre != null) {
            return CompletableFuture.completedFuture(pre);
        }
        return db.submit(c -> {
            Instant now = clock.instant();
            String period = PacificTime.weekKey(now);
            List<String> pool = unclaimedMatching(c, scope, period, p);
            if (pool.size() < p.count()) {
                return new RedeemResult(Status.NOT_ENOUGH, crateId,
                        "Need " + p.count() + " distinct unspent " + p.tier().name().toLowerCase() + (p.combatOnly() ? " combat" : "")
                                + " completions (have " + pool.size() + ")");
            }
            List<String> chosen = new ArrayList<>(pool.subList(0, p.count()));
            List<String> sorted = new ArrayList<>(chosen);
            java.util.Collections.sort(sorted);
            GrantResult g = crates.grantInTx(c, new InternalGrant(scope.account(), scope.realm(), crateId, 1, "internal",
                    "prog:" + period + ":" + crateId + ":" + String.join("+", sorted), null, null, true, CrateService.KIND_GRANT), now);
            return finish(c, scope, period, chosen, "prog:" + crateId, crateId, g, now);
        });
    }

    private List<String> unclaimedMatching(Connection c, Scope scope, String period, ObjectivesConfig.Progression p) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT objective_id FROM ch_completion WHERE realm=? AND account=? AND period_key=? AND claimed_by IS NULL "
                        + "AND objective_id NOT LIKE '\\_\\_%' ESCAPE '\\' ORDER BY completed_at, objective_id")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ObjectiveDef d = config.objectives().get(rs.getString(1));
                    if (d != null && d.enabled() && d.tier() == p.tier() && (!p.combatOnly() || d.combat())) {
                        out.add(d.id());
                    }
                }
            }
        }
        return out;
    }

    /** Weekly (5 distinct objectives), monthly (3 distinct weeks) and mystery (published rotating objective). */
    public CompletableFuture<RedeemResult> redeemMeta(Scope scope, String metaId) {
        String crate = switch (metaId) {
            case "weekly" -> config.weekly().crateId();
            case "monthly" -> config.monthly().crateId();
            case "mystery" -> config.mystery().crateId();
            default -> null;
        };
        if (crate == null) {
            return CompletableFuture.completedFuture(new RedeemResult(Status.LOCKED, null, "Unknown meta objective"));
        }
        RedeemResult pre = crateLock(scope, crate);
        if (pre != null) {
            return CompletableFuture.completedFuture(pre);
        }
        return db.submit(c -> {
            Instant now = clock.instant();
            String period = PacificTime.weekKey(now);
            String month = PacificTime.monthKey(now);
            switch (metaId) {
                case "weekly": {
                    Boolean claimed = completionState(c, scope, period, WEEKLY_META);
                    if (claimed == null) {
                        return new RedeemResult(Status.NOT_COMPLETED, crate, "Complete " + config.weekly().distinct() + " distinct weekly objectives first");
                    }
                    if (claimed) {
                        return new RedeemResult(Status.ALREADY_CLAIMED, crate, "Already redeemed this week");
                    }
                    GrantResult g = crates.grantInTx(c, new InternalGrant(scope.account(), scope.realm(), crate, 1, "internal",
                            "meta:weekly:" + period, null, null, true, CrateService.KIND_GRANT), now);
                    return finishRow(c, scope, period, WEEKLY_META, "meta:weekly", crate, g, now);
                }
                case "monthly": {
                    int weeks = distinctWeeksInMonth(c, scope, month);
                    if (weeks < config.monthly().distinctWeeks()) {
                        return new RedeemResult(Status.NOT_ENOUGH, crate, "Complete the weekly challenge in " + config.monthly().distinctWeeks()
                                + " different weeks this month (have " + weeks + ")");
                    }
                    Boolean claimed = completionState(c, scope, month, MONTHLY_META);
                    if (claimed != null && claimed) {
                        return new RedeemResult(Status.ALREADY_CLAIMED, crate, "Already redeemed this month");
                    }
                    GrantResult g = crates.grantInTx(c, new InternalGrant(scope.account(), scope.realm(), crate, 1, "internal",
                            "meta:monthly:" + month, null, null, true, CrateService.KIND_GRANT), now);
                    if (claimed == null) {
                        insertCompletion(c, scope, month, MONTHLY_META, now);
                    }
                    return finishRow(c, scope, month, MONTHLY_META, "meta:monthly", crate, g, now);
                }
                default: {
                    String published = publishedMystery(now);
                    if (published == null) {
                        return new RedeemResult(Status.LOCKED, crate, "No mystery objective has been published");
                    }
                    Boolean done = completionState(c, scope, period, published);
                    if (done == null) {
                        return new RedeemResult(Status.NOT_COMPLETED, crate, "This week's mystery objective is not complete");
                    }
                    GrantResult g = crates.grantInTx(c, new InternalGrant(scope.account(), scope.realm(), crate, 1, "internal",
                            "meta:mystery:" + period + ":" + published, null, null, true, CrateService.KIND_GRANT), now);
                    return switch (g.status()) {
                        case GRANTED -> new RedeemResult(Status.GRANTED, crate, "Key granted");
                        case ALREADY_GRANTED -> new RedeemResult(Status.ALREADY_CLAIMED, crate, "Already redeemed this week");
                        case CAP_REACHED -> new RedeemResult(Status.CAPPED, crate, g.detail());
                        default -> new RedeemResult(Status.LOCKED, crate, g.detail());
                    };
                }
            }
        });
    }

    /** Published mystery objective id for the week containing {@code now}, or null if the pool is empty. */
    public String publishedMystery(Instant now) {
        List<String> pool = config.mystery().pool();
        if (pool.isEmpty()) {
            return null;
        }
        long weekIndex = Math.floorDiv(PacificTime.weekStart(now).toEpochDay(), 7);
        return pool.get((int) Math.floorMod(weekIndex, (long) pool.size()));
    }

    private int distinctWeeksInMonth(Connection c, Scope scope, String month) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(DISTINCT period_key) FROM ch_completion WHERE realm=? AND account=? AND objective_id=? AND month_key=?")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, WEEKLY_META);
            ps.setString(4, month);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private RedeemResult finish(Connection c, Scope scope, String period, List<String> objectives, String claimedBy, String crate,
                                GrantResult g, Instant now) throws SQLException {
        switch (g.status()) {
            case GRANTED:
            case ALREADY_GRANTED:
                for (String o : objectives) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE ch_completion SET claimed_by=?, claimed_at=? WHERE realm=? AND account=? AND period_key=? AND objective_id=? AND claimed_by IS NULL")) {
                        ps.setString(1, claimedBy);
                        ps.setLong(2, now.toEpochMilli());
                        ps.setString(3, scope.realm().id());
                        ps.setString(4, scope.account().toString());
                        ps.setString(5, period);
                        ps.setString(6, o);
                        ps.executeUpdate();
                    }
                }
                return g.status() == GrantResult.Status.GRANTED
                        ? new RedeemResult(Status.GRANTED, crate, "Key granted")
                        : new RedeemResult(Status.ALREADY_CLAIMED, crate, "Already redeemed");
            case CAP_REACHED:
                return new RedeemResult(Status.CAPPED, crate, g.detail() + " - your completion stays available");
            default:
                return new RedeemResult(Status.LOCKED, crate, g.detail());
        }
    }

    private RedeemResult finishRow(Connection c, Scope scope, String period, String objective, String claimedBy, String crate,
                                   GrantResult g, Instant now) throws SQLException {
        return finish(c, scope, period, List.of(objective), claimedBy, crate, g, now);
    }

    /** @return null if no completion row, else whether it is already claimed */
    private static Boolean completionState(Connection c, Scope scope, String period, String objective) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claimed_by FROM ch_completion WHERE realm=? AND account=? AND period_key=? AND objective_id=?")) {
            ps.setString(1, scope.realm().id());
            ps.setString(2, scope.account().toString());
            ps.setString(3, period);
            ps.setString(4, objective);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return rs.getString(1) != null;
            }
        }
    }

    // -------------------------------------------------------------------------------------- gates

    private RedeemResult lockCheck(Scope scope, ObjectiveDef d) {
        if (!active(scope.realm())) {
            return new RedeemResult(Status.LOCKED, d.crateId(), "Challenges are not active");
        }
        if (!d.enabled()) {
            return new RedeemResult(Status.LOCKED, d.crateId(), "Objective is disabled");
        }
        if (d.requires() != null && !providerOk.test(d.requires())) {
            return new RedeemResult(Status.LOCKED, d.crateId(), "Requires a verified " + d.requires() + " integration");
        }
        return crateLock(scope, d.crateId());
    }

    private RedeemResult crateLock(Scope scope, String crateId) {
        if (!active(scope.realm())) {
            return new RedeemResult(Status.LOCKED, crateId, "Challenges are not active");
        }
        return producers.internalGateFailure(scope.realm(), crateId)
                .map(f -> new RedeemResult(Status.LOCKED, crateId, f.detail()))
                .orElse(null);
    }

    // -------------------------------------------------------------------------------------- snapshot

    public CompletableFuture<Snapshot> snapshot(Scope scope) {
        return db.submit(c -> {
            Instant now = clock.instant();
            String period = PacificTime.weekKey(now);
            String month = PacificTime.monthKey(now);
            Map<Metric, Integer> counters = counters(c, scope, period);
            Map<String, Boolean> state = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT objective_id,claimed_by FROM ch_completion WHERE realm=? AND account=? AND period_key IN (?,?)")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                ps.setString(3, period);
                ps.setString(4, month);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        state.put(rs.getString(1), rs.getString(2) != null);
                    }
                }
            }
            List<ObjectiveView> views = new ArrayList<>();
            for (ObjectiveDef d : config.objectives().values()) {
                int[][] prog = new int[d.requirements().size()][2];
                for (int i = 0; i < prog.length; i++) {
                    ObjectiveDef.Requirement r = d.requirements().get(i);
                    prog[i][0] = Math.min(counters.getOrDefault(r.metric(), 0), r.target());
                    prog[i][1] = r.target();
                }
                String lock = null;
                if (!d.enabled()) {
                    lock = "Disabled";
                } else if (d.requires() != null && !providerOk.test(d.requires())) {
                    lock = "Needs " + d.requires() + " integration";
                }
                views.add(new ObjectiveView(d, prog, state.containsKey(d.id()), Boolean.TRUE.equals(state.get(d.id())), lock));
            }
            List<ProgressionView> pv = new ArrayList<>();
            for (ObjectivesConfig.Progression p : config.progressions()) {
                int available = unclaimedMatching(c, scope, period, p).size();
                String lock = producers.internalGateFailure(scope.realm(), p.crateId()).map(GrantResult::detail).orElse(null);
                pv.add(new ProgressionView(p, available, lock == null, lock));
            }
            List<MetaView> metas = new ArrayList<>();
            int distinct = completedObjectiveIds(c, scope, period).size();
            metas.add(meta("weekly", config.weekly().crateId(), "Weekly Challenge", state.containsKey(WEEKLY_META),
                    Boolean.TRUE.equals(state.get(WEEKLY_META)), distinct + "/" + config.weekly().distinct() + " distinct objectives", scope));
            int weeks = distinctWeeksInMonth(c, scope, month);
            metas.add(meta("monthly", config.monthly().crateId(), "Monthly Challenge", weeks >= config.monthly().distinctWeeks(),
                    Boolean.TRUE.equals(state.get(MONTHLY_META)), weeks + "/" + config.monthly().distinctWeeks() + " weeks this month", scope));
            String published = publishedMystery(now);
            boolean mysteryDone = published != null && state.containsKey(published);
            MetaView mv = meta("mystery", config.mystery().crateId(), "Mystery Objective", mysteryDone, false,
                    published == null ? "not published" : "published this week", scope);
            metas.add(published == null
                    ? new MetaView(mv.id(), mv.crateId(), mv.label(), false, false, mv.detail(), "No mystery objective configured")
                    : mv);
            return new Snapshot(period, PacificTime.weekEnd(now), active(scope.realm()), views, pv, metas);
        });
    }

    private MetaView meta(String id, String crate, String label, boolean ready, boolean claimed, String detail, Scope scope) {
        String lock = producers.internalGateFailure(scope.realm(), crate).map(GrantResult::detail).orElse(null);
        return new MetaView(id, crate, label, ready, claimed, detail, lock);
    }

    // -------------------------------------------------------------------------------------- areas & placement marks

    /** True only the first time this account enters this area cell in this world. */
    public CompletableFuture<Boolean> markArea(Scope scope, String world, int ax, int az) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR IGNORE INTO ch_area_visit(realm,account,world,ax,az) VALUES(?,?,?,?,?)")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                ps.setString(3, world);
                ps.setInt(4, ax);
                ps.setInt(5, az);
                return ps.executeUpdate() == 1;
            }
        });
    }

    /** Remember a player-placed ore/crop/snow block so breaking it never counts. */
    public CompletableFuture<Void> markPlaced(String world, int x, int y, int z) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO ch_placed_mark(world,x,y,z) VALUES(?,?,?,?)")) {
                ps.setString(1, world);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** True if the block position was marked as player-placed (and clears the mark). */
    public CompletableFuture<Boolean> consumePlacedMark(String world, int x, int y, int z) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM ch_placed_mark WHERE world=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, world);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                return ps.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Boolean> isPlacedMarked(String world, int x, int y, int z) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM ch_placed_mark WHERE world=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, world);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    /** Placement credit location dedupe: a location can credit an account once per Pacific week. */
    public CompletableFuture<Boolean> creditPlacementOnce(Scope scope, String world, int x, int y, int z) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR IGNORE INTO ch_place_credit(realm,account,period_key,world,x,y,z) VALUES(?,?,?,?,?,?,?)")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                ps.setString(3, PacificTime.weekKey(clock.instant()));
                ps.setString(4, world);
                ps.setInt(5, x);
                ps.setInt(6, y);
                ps.setInt(7, z);
                return ps.executeUpdate() == 1;
            }
        });
    }
}
