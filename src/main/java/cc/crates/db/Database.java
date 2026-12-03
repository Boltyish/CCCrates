package cc.crates.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Logger;

/**
 * SQLite access. All work is submitted to a dedicated executor (never the Bukkit main thread) and executed inside
 * explicit BEGIN IMMEDIATE transactions; a single connection is serialized by a lock so unit tests may use a direct
 * executor safely. Never touch Bukkit API from inside a {@link Work}.
 */
public final class Database implements AutoCloseable {
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /** Ordered, append-only migrations. Index i upgrades user_version i to i+1. */
    static final List<String[]> MIGRATIONS = List.<String[]>of(
            new String[]{
                    "CREATE TABLE accounts(account TEXT PRIMARY KEY, name TEXT NOT NULL, name_lc TEXT NOT NULL, first_seen INTEGER NOT NULL, last_seen INTEGER NOT NULL)",
                    "CREATE INDEX idx_accounts_name ON accounts(name_lc)",
                    "CREATE TABLE key_balance(realm TEXT NOT NULL, account TEXT NOT NULL, crate_id TEXT NOT NULL, balance INTEGER NOT NULL CHECK(balance >= 0), PRIMARY KEY(realm, account, crate_id))",
                    "CREATE TABLE key_ledger(id INTEGER PRIMARY KEY AUTOINCREMENT, realm TEXT NOT NULL, account TEXT NOT NULL, crate_id TEXT NOT NULL, delta INTEGER NOT NULL, kind TEXT NOT NULL, producer TEXT NOT NULL, source_event_id TEXT NOT NULL, scope_id TEXT, actor TEXT, created_at INTEGER NOT NULL, UNIQUE(realm, account, crate_id, producer, source_event_id))",
                    "CREATE TABLE cap_usage(realm TEXT NOT NULL, account TEXT NOT NULL, rule_key TEXT NOT NULL, period_key TEXT NOT NULL, used INTEGER NOT NULL CHECK(used >= 0), PRIMARY KEY(realm, account, rule_key, period_key))",
                    "CREATE TABLE openings(id TEXT PRIMARY KEY, realm TEXT NOT NULL, account TEXT NOT NULL, crate_id TEXT NOT NULL, outcome_id TEXT NOT NULL, outcome_json TEXT NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, ledger_id INTEGER, note TEXT)",
                    "CREATE INDEX idx_openings_acc ON openings(realm, account, state)",
                    "CREATE TABLE audit(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, realm TEXT, account TEXT, actor TEXT NOT NULL, action TEXT NOT NULL, detail TEXT)",
                    "CREATE TABLE placements(id INTEGER PRIMARY KEY AUTOINCREMENT, realm TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, crate_id TEXT NOT NULL, created_by TEXT NOT NULL, created_at INTEGER NOT NULL, UNIQUE(world, x, y, z))",
                    "CREATE TABLE preferences(realm TEXT NOT NULL, account TEXT NOT NULL, guaranteed INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(realm, account))",
                    "CREATE TABLE ch_progress(realm TEXT NOT NULL, account TEXT NOT NULL, period_key TEXT NOT NULL, metric TEXT NOT NULL, count INTEGER NOT NULL, PRIMARY KEY(realm, account, period_key, metric))",
                    "CREATE TABLE ch_completion(realm TEXT NOT NULL, account TEXT NOT NULL, period_key TEXT NOT NULL, objective_id TEXT NOT NULL, completed_at INTEGER NOT NULL, month_key TEXT NOT NULL, claimed_by TEXT, claimed_at INTEGER, PRIMARY KEY(realm, account, period_key, objective_id))",
                    "CREATE TABLE ch_area_visit(realm TEXT NOT NULL, account TEXT NOT NULL, world TEXT NOT NULL, ax INTEGER NOT NULL, az INTEGER NOT NULL, PRIMARY KEY(realm, account, world, ax, az))",
                    "CREATE TABLE ch_placed_mark(world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, PRIMARY KEY(world, x, y, z))",
                    "CREATE TABLE ch_place_credit(realm TEXT NOT NULL, account TEXT NOT NULL, period_key TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, PRIMARY KEY(realm, account, period_key, world, x, y, z))"
            }
    );

    public static final int CURRENT_VERSION = MIGRATIONS.size();

    private final Connection connection;
    private final Executor executor;
    private final Object lock = new Object();
    private final Path file;

    private Database(Connection connection, Executor executor, Path file) {
        this.connection = connection;
        this.executor = executor;
        this.file = file;
    }

    /** Opens (creating/migrating) the database. An existing file is copied to a timestamped backup before any migration. */
    public static Database open(Path file, Executor executor, Logger log) throws SQLException, IOException {
        boolean existed = file != null && Files.exists(file);
        String url = file == null ? "jdbc:sqlite::memory:" : "jdbc:sqlite:" + file.toAbsolutePath();
        Connection c;
        try {
            Class.forName("org.sqlite.JDBC");
            c = DriverManager.getConnection(url);
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC driver not available on this server", e);
        }
        Database db = new Database(c, executor, file);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
            if (file != null) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
            }
        }
        db.migrate(existed, log);
        return db;
    }

    private int version() throws SQLException {
        try (Statement st = connection.createStatement(); var rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void migrate(boolean existed, Logger log) throws SQLException, IOException {
        int v = version();
        if (v > CURRENT_VERSION) {
            throw new SQLException("Database schema v" + v + " is newer than this plugin supports (v" + CURRENT_VERSION + "); refusing to start");
        }
        if (v == CURRENT_VERSION) {
            return;
        }
        if (existed && v > 0 && file != null) {
            Path backup = file.resolveSibling(file.getFileName() + ".pre-v" + CURRENT_VERSION + "-from-v" + v + ".bak");
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            if (log != null) {
                log.info("Database backup written before migration: " + backup.getFileName());
            }
        }
        for (int i = v; i < CURRENT_VERSION; i++) {
            final int target = i + 1;
            tx(c -> {
                try (Statement st = c.createStatement()) {
                    for (String sql : MIGRATIONS.get(target - 1)) {
                        st.execute(sql);
                    }
                    st.execute("PRAGMA user_version=" + target);
                }
                return null;
            });
            if (log != null) {
                log.info("Database migrated to schema v" + target);
            }
        }
    }

    /** Synchronous transaction on the calling thread (db thread or tests). */
    public <T> T tx(Work<T> work) throws SQLException {
        synchronized (lock) {
            boolean oldAuto = connection.getAutoCommit();
            try (Statement st = connection.createStatement()) {
                connection.setAutoCommit(true);
                st.execute("BEGIN IMMEDIATE");
                try {
                    T out = work.run(connection);
                    st.execute("COMMIT");
                    return out;
                } catch (SQLException | RuntimeException e) {
                    try {
                        st.execute("ROLLBACK");
                    } catch (SQLException ignored) {
                        // connection already rolled back
                    }
                    throw e;
                }
            } finally {
                connection.setAutoCommit(oldAuto);
            }
        }
    }

    /** Asynchronous transaction on the database executor. */
    public <T> CompletableFuture<T> submit(Work<T> work) {
        CompletableFuture<T> f = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    f.complete(tx(work));
                } catch (Throwable t) {
                    f.completeExceptionally(t);
                }
            });
        } catch (RuntimeException e) {
            f.completeExceptionally(e);
        }
        return f;
    }

    public Path file() {
        return file;
    }

    @Override
    public void close() {
        synchronized (lock) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // closing on shutdown
            }
        }
    }
}
