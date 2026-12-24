package cc.crates.service;

import cc.crates.api.GrantRequest;
import cc.crates.api.GrantResult;
import cc.crates.api.RewardRealm;
import cc.crates.catalog.CatalogLoader.Catalog;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.Outcome;
import cc.crates.db.Database;
import cc.crates.realm.RealmGate.Scope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Owns keys, caps, prize selection and the claim state machine. All persistence runs through {@link Database}
 * (off the main thread). Nothing here touches Bukkit.
 */
public final class CrateService {
    public static final String KIND_GRANT = "GRANT";
    public static final String KIND_ADMIN_GRANT = "ADMIN_GRANT";
    public static final String KIND_ADMIN_TAKE = "ADMIN_TAKE";
    public static final String KIND_REDEEM = "REDEEM";

    public record InternalGrant(UUID account, RewardRealm realm, String crateId, int count, String producer,
                                String sourceEventId, String scopeId, String actor, boolean enforceCaps, String kind) {
    }

    public record OpenResult(Status status, Claim claim, String detail) {
        public enum Status { OPENED, NO_KEY, UNKNOWN_CRATE, LOCKED }
    }

    public record AccountRef(UUID account, String name) {
    }

    private final Database db;
    private final Catalog catalog;
    private final Supplier<Settings> settings;
    private final Clock clock;
    private final RandomSource random;

    public CrateService(Database db, Catalog catalog, Supplier<Settings> settings, Clock clock, RandomSource random) {
        this.db = db;
        this.catalog = catalog;
        this.settings = settings;
        this.clock = clock;
        this.random = random;
    }

    public Catalog catalog() {
        return catalog;
    }

    public Database database() {
        return db;
    }

    // ---------------------------------------------------------------- definitions / enablement

    public boolean crateEnabled(CrateDefinition d) {
        Settings s = settings.get();
        return s.realm(d.realm()).enabled() && s.crateOverride(d.id()).map(Settings.CrateOverride::enabled)
                .filter(java.util.Objects::nonNull).orElse(d.enabledByDefault());
    }

    /** How a crate's keys are earned and limited, as players read it: the catalog's text, or that of the enabled producers. */
    public record Rules(List<String> earn, String limit) {
    }

    public Rules rules(CrateDefinition def) {
        List<String> earn = new ArrayList<>();
        boolean uncapped = false;
        for (Settings.ProducerSettings p : settings.get().producers().values()) {
            if (p.enabled() && p.allowsCrate(def.id())) {
                earn.addAll(p.note());
                uncapped |= p.uncapped();
            }
        }
        return new Rules(earn.isEmpty() ? List.of(def.keySource()) : List.copyOf(earn),
                uncapped ? "none for these, " + def.cap() + " from other sources" : def.cap().toString());
    }

    public boolean keySourceEnabled(CrateDefinition d) {
        return settings.get().crateOverride(d.id()).map(Settings.CrateOverride::keySourceEnabled)
                .filter(java.util.Objects::nonNull).orElse(d.keySourceEnabledByDefault());
    }

    // ---------------------------------------------------------------- grants

    /** Mint a key entitlement transactionally (idempotent, capped). Gating of WHO may call this is done by the caller. */
    public CompletableFuture<GrantResult> grant(InternalGrant g) {
        return db.submit(c -> grantTx(c, g, clock.instant()));
    }

    /** Grant inside a caller-owned transaction so an entitlement can be consumed and minted atomically. */
    public GrantResult grantInTx(Connection c, InternalGrant g, Instant now) throws SQLException {
        return grantTx(c, g, now);
    }

    GrantResult grantTx(Connection c, InternalGrant g, Instant now) throws SQLException {
        CrateDefinition def = catalog.get(g.crateId());
        if (def == null || def.realm() != g.realm()) {
            return GrantResult.denied("Unknown crate for realm");
        }
        if (g.count() < 1 || g.count() > GrantRequest.MAX_COUNT) {
            return GrantResult.denied("Invalid count");
        }
        long ts = now.toEpochMilli();
        // 1. idempotency: same producer + source event never mints twice.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM key_ledger WHERE realm=? AND account=? AND crate_id=? AND producer=? AND source_event_id=?")) {
            ps.setString(1, g.realm().id());
            ps.setString(2, g.account().toString());
            ps.setString(3, g.crateId());
            ps.setString(4, g.producer());
            ps.setString(5, g.sourceEventId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return GrantResult.already("Source event already applied");
                }
            }
        }
        // 2. caps
        List<CapPolicy.Rule> rules;
        try {
            boolean uncapped = settings.get().producer(g.producer()).map(Settings.ProducerSettings::uncapped).orElse(false);
            rules = uncapped ? List.of() : CapPolicy.rules(def, g.scopeId(), now, settings.get().caps());
        } catch (IllegalArgumentException e) {
            return GrantResult.denied(e.getMessage());
        }
        boolean enforce = g.enforceCaps() || !settings.get().caps().allowAdminOverride();
        if (enforce) {
            for (CapPolicy.Rule r : rules) {
                if (used(c, g.realm(), g.account(), r) + g.count() > r.limit()) {
                    return GrantResult.capped("Cap reached: " + r.label());
                }
            }
        }
        // 3. mint
        long ledgerId = insertLedger(c, g.realm(), g.account(), g.crateId(), g.count(), g.kind(), g.producer(),
                g.sourceEventId(), g.scopeId(), g.actor(), ts);
        addBalance(c, g.realm(), g.account(), g.crateId(), g.count());
        for (CapPolicy.Rule r : rules) {
            addUsage(c, g.realm(), g.account(), r, g.count());
        }
        audit(c, ts, g.realm(), g.account(), g.actor() == null ? g.producer() : g.actor(), "KEY_GRANT",
                g.crateId() + " x" + g.count() + " producer=" + g.producer() + " source=" + g.sourceEventId()
                        + (g.scopeId() == null ? "" : " scope=" + g.scopeId()) + " ledger=" + ledgerId);
        return GrantResult.granted(g.count(), "Granted");
    }

    private static int used(Connection c, RewardRealm realm, UUID account, CapPolicy.Rule r) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT used FROM cap_usage WHERE realm=? AND account=? AND rule_key=? AND period_key=?")) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, r.ruleKey());
            ps.setString(4, r.periodKey());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static void addUsage(Connection c, RewardRealm realm, UUID account, CapPolicy.Rule r, int n) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO cap_usage(realm,account,rule_key,period_key,used) VALUES(?,?,?,?,?) "
                        + "ON CONFLICT(realm,account,rule_key,period_key) DO UPDATE SET used=used+excluded.used")) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, r.ruleKey());
            ps.setString(4, r.periodKey());
            ps.setInt(5, n);
            ps.executeUpdate();
        }
    }

    private static long insertLedger(Connection c, RewardRealm realm, UUID account, String crate, int delta, String kind,
                                     String producer, String source, String scope, String actor, long ts) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO key_ledger(realm,account,crate_id,delta,kind,producer,source_event_id,scope_id,actor,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, crate);
            ps.setInt(4, delta);
            ps.setString(5, kind);
            ps.setString(6, producer);
            ps.setString(7, source);
            ps.setString(8, scope);
            ps.setString(9, actor);
            ps.setLong(10, ts);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        }
    }

    private static void addBalance(Connection c, RewardRealm realm, UUID account, String crate, int n) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO key_balance(realm,account,crate_id,balance) VALUES(?,?,?,?) "
                        + "ON CONFLICT(realm,account,crate_id) DO UPDATE SET balance=balance+excluded.balance")) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, crate);
            ps.setInt(4, n);
            ps.executeUpdate();
        }
    }

    private static boolean takeBalance(Connection c, RewardRealm realm, UUID account, String crate, int n) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE key_balance SET balance=balance-? WHERE realm=? AND account=? AND crate_id=? AND balance>=?")) {
            ps.setInt(1, n);
            ps.setString(2, realm.id());
            ps.setString(3, account.toString());
            ps.setString(4, crate);
            ps.setInt(5, n);
            return ps.executeUpdate() == 1;
        }
    }

    // ---------------------------------------------------------------- balances

    public CompletableFuture<Integer> balance(UUID account, RewardRealm realm, String crateId) {
        return db.submit(c -> balanceTx(c, realm, account, crateId));
    }

    static int balanceTx(Connection c, RewardRealm realm, UUID account, String crateId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT balance FROM key_balance WHERE realm=? AND account=? AND crate_id=?")) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, crateId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public CompletableFuture<Map<String, Integer>> balances(Scope scope) {
        return db.submit(c -> {
            Map<String, Integer> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT crate_id,balance FROM key_balance WHERE realm=? AND account=? AND balance>0 ORDER BY crate_id")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getInt(2));
                    }
                }
            }
            return out;
        });
    }

    /** Remove keys administratively (audited). Does NOT reduce cap usage, so removal can never free cap for re-minting. */
    public CompletableFuture<Boolean> adminTake(UUID account, RewardRealm realm, String crateId, int count, String actor) {
        return db.submit(c -> {
            CrateDefinition def = catalog.get(crateId);
            if (def == null || def.realm() != realm || count < 1) {
                return false;
            }
            long ts = clock.millis();
            if (!takeBalance(c, realm, account, crateId, count)) {
                return false;
            }
            insertLedger(c, realm, account, crateId, -count, KIND_ADMIN_TAKE, "admin", UUID.randomUUID().toString(), null, actor, ts);
            audit(c, ts, realm, account, actor, "KEY_TAKE", crateId + " x" + count);
            return true;
        });
    }

    // ---------------------------------------------------------------- opening

    public CompletableFuture<OpenResult> open(Scope scope, String crateId, boolean guaranteed) {
        return db.submit(c -> openTx(c, scope, crateId, guaranteed, clock.instant()));
    }

    OpenResult openTx(Connection c, Scope scope, String crateId, boolean guaranteed, Instant now) throws SQLException {
        CrateDefinition def = catalog.get(crateId);
        if (def == null || def.realm() != scope.realm()) {
            return new OpenResult(OpenResult.Status.UNKNOWN_CRATE, null, "Unknown crate");
        }
        if (!takeBalance(c, scope.realm(), scope.account(), crateId, 1)) {
            return new OpenResult(OpenResult.Status.NO_KEY, null, "No key");
        }
        Outcome selected = select(def, guaranteed && settings.get().guaranteedOption());
        String id = UUID.randomUUID().toString();
        long ts = now.toEpochMilli();
        long ledger = insertLedger(c, scope.realm(), scope.account(), crateId, -1, KIND_REDEEM, "redeem", id, null, null, ts);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO openings(id,realm,account,crate_id,outcome_id,outcome_json,state,created_at,updated_at,ledger_id) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, scope.realm().id());
            ps.setString(3, scope.account().toString());
            ps.setString(4, crateId);
            ps.setString(5, selected.id());
            ps.setString(6, OutcomeJson.toJson(selected));
            ps.setString(7, Claim.State.PENDING.name());
            ps.setLong(8, ts);
            ps.setLong(9, ts);
            ps.setLong(10, ledger);
            ps.executeUpdate();
        }
        audit(c, ts, scope.realm(), scope.account(), scope.account().toString(), "CRATE_OPEN",
                crateId + " outcome=" + selected.id() + " claim=" + id);
        return new OpenResult(OpenResult.Status.OPENED,
                new Claim(id, scope.realm(), scope.account(), crateId, selected, Claim.State.PENDING, ts, ts, null), "Opened");
    }

    Outcome select(CrateDefinition def, boolean guaranteed) {
        if (guaranteed) {
            Outcome best = def.outcomes().get(0);
            for (Outcome o : def.outcomes()) {
                if (o.weight() > best.weight()) {
                    best = o;
                }
            }
            return best;
        }
        int roll = random.nextInt(def.totalWeight());
        int acc = 0;
        for (Outcome o : def.outcomes()) {
            acc += o.weight();
            if (roll < acc) {
                return o;
            }
        }
        throw new IllegalStateException("weights do not cover roll");
    }

    // ---------------------------------------------------------------- claims

    public CompletableFuture<List<Claim>> claims(Scope scope, Claim.State state) {
        return db.submit(c -> claimsTx(c, scope.realm(), scope.account(), state));
    }

    static List<Claim> claimsTx(Connection c, RewardRealm realm, UUID account, Claim.State state) throws SQLException {
        List<Claim> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id,crate_id,outcome_json,state,created_at,updated_at,note FROM openings WHERE realm=? AND account=? AND state=? ORDER BY created_at")) {
            ps.setString(1, realm.id());
            ps.setString(2, account.toString());
            ps.setString(3, state.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readClaim(rs, realm, account));
                }
            }
        }
        return out;
    }

    private static Claim readClaim(ResultSet rs, RewardRealm realm, UUID account) throws SQLException {
        return new Claim(rs.getString(1), realm, account, rs.getString(2), OutcomeJson.fromJson(rs.getString(3)),
                Claim.State.valueOf(rs.getString(4)), rs.getLong(5), rs.getLong(6), rs.getString(7));
    }

    /** Compare-and-set state change; returns true only if the claim was in {@code from} and belonged to the scope. */
    public CompletableFuture<Boolean> transition(Scope scope, String claimId, Claim.State from, Claim.State to, String note) {
        return db.submit(c -> transitionTx(c, scope.realm(), scope.account(), claimId, from, to, note, clock.millis()));
    }

    static boolean transitionTx(Connection c, RewardRealm realm, UUID account, String claimId, Claim.State from, Claim.State to,
                                String note, long ts) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE openings SET state=?, updated_at=?, note=COALESCE(?, note) WHERE id=? AND realm=? AND account=? AND state=?")) {
            ps.setString(1, to.name());
            ps.setLong(2, ts);
            ps.setString(3, note);
            ps.setString(4, claimId);
            ps.setString(5, realm.id());
            ps.setString(6, account.toString());
            ps.setString(7, from.name());
            boolean ok = ps.executeUpdate() == 1;
            if (ok) {
                audit(c, ts, realm, account, "system", "CLAIM_" + to.name(), claimId + (note == null ? "" : " " + note));
            }
            return ok;
        }
    }

    /**
     * Startup recovery. A claim found DELIVERING cannot be proven delivered or undelivered (crash between the
     * database stage and the Bukkit inventory stage, or between inventory and database). It is marked UNCERTAIN for
     * owner reconciliation and is NEVER auto-redelivered or discarded.
     */
    public CompletableFuture<Integer> recoverOnStartup() {
        return db.submit(c -> {
            long ts = clock.millis();
            List<String[]> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id,realm,account FROM openings WHERE state='DELIVERING'");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
                }
            }
            for (String[] r : rows) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE openings SET state='UNCERTAIN', updated_at=?, note='delivery interrupted; owner reconciliation required' WHERE id=? AND state='DELIVERING'")) {
                    ps.setLong(1, ts);
                    ps.setString(2, r[0]);
                    ps.executeUpdate();
                }
                audit(c, ts, RewardRealm.parse(r[1]).orElse(null), UUID.fromString(r[2]), "system", "CLAIM_UNCERTAIN", r[0]);
            }
            return rows.size();
        });
    }

    /** Owner reconciliation of an UNCERTAIN claim: DELIVERED (confirmed), PENDING (explicit redeliver) or VOID. */
    public CompletableFuture<Boolean> resolveUncertain(String claimId, Claim.State target, String actor) {
        if (target != Claim.State.DELIVERED && target != Claim.State.PENDING && target != Claim.State.VOID) {
            return CompletableFuture.completedFuture(false);
        }
        return db.submit(c -> {
            long ts = clock.millis();
            String realm = null;
            String account = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT realm,account FROM openings WHERE id=? AND state='UNCERTAIN'")) {
                ps.setString(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    realm = rs.getString(1);
                    account = rs.getString(2);
                }
            }
            boolean ok;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE openings SET state=?, updated_at=?, note=? WHERE id=? AND state='UNCERTAIN'")) {
                ps.setString(1, target.name());
                ps.setLong(2, ts);
                ps.setString(3, "reconciled by " + actor);
                ps.setString(4, claimId);
                ok = ps.executeUpdate() == 1;
            }
            if (ok) {
                audit(c, ts, RewardRealm.parse(realm).orElse(null), UUID.fromString(account), actor,
                        "CLAIM_RECONCILED_" + target.name(), claimId);
            }
            return ok;
        });
    }

    public CompletableFuture<List<Claim>> uncertainClaims() {
        return db.submit(c -> {
            List<Claim> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id,realm,account,crate_id,outcome_json,state,created_at,updated_at,note FROM openings WHERE state='UNCERTAIN' ORDER BY created_at");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Claim(rs.getString(1), RewardRealm.parse(rs.getString(2)).orElseThrow(),
                            UUID.fromString(rs.getString(3)), rs.getString(4), OutcomeJson.fromJson(rs.getString(5)),
                            Claim.State.valueOf(rs.getString(6)), rs.getLong(7), rs.getLong(8), rs.getString(9)));
                }
            }
            return out;
        });
    }

    /** Test hook: mint ONE key without gates or caps; {@code token} only makes the ledger row unique. Not used by production code. */
    public void adminGrantForTest(UUID account, String crateId, int token) {
        grantKeysForTest(account, crateId, 1, "t" + token);
    }

    /** Test hook: mint {@code count} keys without gates or caps. Not used by production code. */
    public void grantKeysForTest(UUID account, String crateId, int count) {
        grantKeysForTest(account, crateId, count, "n" + count);
    }

    private void grantKeysForTest(UUID account, String crateId, int count, String tag) {
        CrateDefinition d = catalog.get(crateId);
        try {
            db.tx(c -> {
                insertLedger(c, d.realm(), account, crateId, count, KIND_ADMIN_GRANT, "test", tag + UUID.randomUUID(), null, "test", clock.millis());
                addBalance(c, d.realm(), account, crateId, count);
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Test hook: one weighted selection with the production algorithm. */
    public Outcome selectForTest(CrateDefinition def) {
        return select(def, false);
    }

    // ---------------------------------------------------------------- accounts / audit / preferences

    /** Remember a VERIFIED authenticated account's current name (for username-based admin UI; no manual UUIDs). */
    public CompletableFuture<Void> touchAccount(UUID account, String name) {
        return db.submit(c -> {
            long ts = clock.millis();
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO accounts(account,name,name_lc,first_seen,last_seen) VALUES(?,?,?,?,?) "
                            + "ON CONFLICT(account) DO UPDATE SET name=excluded.name,name_lc=excluded.name_lc,last_seen=excluded.last_seen")) {
                ps.setString(1, account.toString());
                ps.setString(2, name);
                ps.setString(3, name.toLowerCase(Locale.ROOT));
                ps.setLong(4, ts);
                ps.setLong(5, ts);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Resolve a name to exactly one known verified account; empty when unknown or ambiguous. */
    public CompletableFuture<Optional<AccountRef>> resolveName(String name) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT account,name FROM accounts WHERE name_lc=?")) {
                ps.setString(1, name.toLowerCase(Locale.ROOT));
                try (ResultSet rs = ps.executeQuery()) {
                    AccountRef found = null;
                    while (rs.next()) {
                        if (found != null) {
                            return Optional.<AccountRef>empty();
                        }
                        found = new AccountRef(UUID.fromString(rs.getString(1)), rs.getString(2));
                    }
                    return Optional.ofNullable(found);
                }
            }
        });
    }

    public CompletableFuture<Void> auditEvent(RewardRealm realm, UUID account, String actor, String action, String detail) {
        return db.submit(c -> {
            audit(c, clock.millis(), realm, account, actor, action, detail);
            return null;
        });
    }

    static void audit(Connection c, long ts, RewardRealm realm, UUID account, String actor, String action, String detail) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO audit(ts,realm,account,actor,action,detail) VALUES(?,?,?,?,?,?)")) {
            ps.setLong(1, ts);
            ps.setString(2, realm == null ? null : realm.id());
            ps.setString(3, account == null ? null : account.toString());
            ps.setString(4, actor == null ? "system" : actor);
            ps.setString(5, action);
            ps.setString(6, detail);
            ps.executeUpdate();
        }
    }

    public CompletableFuture<List<String>> recentAudit(UUID account, int limit) {
        return db.submit(c -> {
            List<String> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT ts,realm,actor,action,detail FROM audit WHERE account=? ORDER BY id DESC LIMIT ?")) {
                ps.setString(1, account.toString());
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(Instant.ofEpochMilli(rs.getLong(1)) + " " + rs.getString(2) + " " + rs.getString(3) + " "
                                + rs.getString(4) + " " + rs.getString(5));
                    }
                }
            }
            return out;
        });
    }

    public CompletableFuture<Boolean> guaranteedPreference(Scope scope) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT guaranteed FROM preferences WHERE realm=? AND account=?")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getInt(1) == 1;
                }
            }
        });
    }

    public CompletableFuture<Void> setGuaranteedPreference(Scope scope, boolean on) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO preferences(realm,account,guaranteed) VALUES(?,?,?) ON CONFLICT(realm,account) DO UPDATE SET guaranteed=excluded.guaranteed")) {
                ps.setString(1, scope.realm().id());
                ps.setString(2, scope.account().toString());
                ps.setInt(3, on ? 1 : 0);
                ps.executeUpdate();
            }
            return null;
        });
    }
}
