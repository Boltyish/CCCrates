package cc.votes;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * SQLite (the driver Paper ships). Votes are rare and must survive a crash, so every write is a small synchronous statement. The voter's
 * IP address, which NuVotifier also delivers, is deliberately never stored.
 */
public final class Db implements AutoCloseable {
    public interface Row<T> { T map(ResultSet r) throws SQLException; }

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS vote(id INTEGER PRIMARY KEY AUTOINCREMENT, site TEXT NOT NULL, service TEXT NOT NULL, name TEXT NOT NULL, name_lower TEXT NOT NULL, stamp TEXT NOT NULL, "
            + "received INTEGER NOT NULL, state TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '', account TEXT, settled INTEGER, retry_at INTEGER NOT NULL DEFAULT 0, told INTEGER NOT NULL DEFAULT 0, voted INTEGER NOT NULL DEFAULT 0, day TEXT NOT NULL DEFAULT '')",
        "CREATE INDEX IF NOT EXISTS vote_state ON vote(state, retry_at)",
        "CREATE INDEX IF NOT EXISTS vote_name ON vote(name_lower, received)",
        "CREATE INDEX IF NOT EXISTS vote_time ON vote(received)",
        "CREATE TABLE IF NOT EXISTS account(uuid TEXT PRIMARY KEY, name TEXT NOT NULL, name_lower TEXT NOT NULL, seen INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS account_name ON account(name_lower)",
        "CREATE INDEX IF NOT EXISTS vote_account ON vote(account)",
        "CREATE TABLE IF NOT EXISTS reward(id INTEGER PRIMARY KEY AUTOINCREMENT, account TEXT NOT NULL, day TEXT NOT NULL, earned INTEGER NOT NULL, UNIQUE(account, day))",
        "CREATE TABLE IF NOT EXISTS claim(reward INTEGER NOT NULL, part TEXT NOT NULL, item TEXT NOT NULL, place TEXT NOT NULL, before INTEGER NOT NULL, state TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(reward, part))",
    };

    private final Connection c;

    public Db(File file) throws SQLException {
        if (file.getParentFile() != null) file.getParentFile().mkdirs();
        try { Class.forName("org.sqlite.JDBC"); } catch (ClassNotFoundException e) { throw new SQLException("no SQLite driver", e); }
        c = DriverManager.getConnection("jdbc:sqlite:" + file.getPath());
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA synchronous=FULL");      // a stored vote must survive a power cut
            s.execute("PRAGMA busy_timeout=5000");
            for (String q : SCHEMA) s.execute(q);
            // votes.db of 1.0.0: the columns are added, the votes stay. Votes fills them in.
            for (String[] n : new String[][] {{"voted", "INTEGER NOT NULL DEFAULT 0"}, {"day", "TEXT NOT NULL DEFAULT ''"}})
                if (count("SELECT COUNT(*) FROM pragma_table_info('vote') WHERE name = ?", n[0]) == 0) s.execute("ALTER TABLE vote ADD COLUMN " + n[0] + " " + n[1]);
        }
    }

    private PreparedStatement bind(String sql, Object... a) throws SQLException {
        PreparedStatement p = c.prepareStatement(sql);
        for (int i = 0; i < a.length; i++) p.setObject(i + 1, a[i] instanceof java.util.UUID u ? u.toString() : a[i] instanceof Enum<?> e ? e.name() : a[i] instanceof java.time.LocalDate d ? d.toString() : a[i]);
        return p;
    }

    /** Changed rows. */
    public synchronized int run(String sql, Object... a) throws SQLException { try (PreparedStatement p = bind(sql, a)) { return p.executeUpdate(); } }

    public synchronized long insert(String sql, Object... a) throws SQLException {
        try (PreparedStatement p = bind(sql, a)) { p.executeUpdate(); }
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT last_insert_rowid()")) { r.next(); return r.getLong(1); }
    }

    public synchronized <T> List<T> list(String sql, Row<T> m, Object... a) throws SQLException {
        try (PreparedStatement p = bind(sql, a); ResultSet r = p.executeQuery()) { List<T> l = new ArrayList<>(); while (r.next()) l.add(m.map(r)); return l; }
    }

    public <T> T one(String sql, Row<T> m, Object... a) throws SQLException { List<T> l = list(sql, m, a); return l.isEmpty() ? null : l.get(0); }

    public long count(String sql, Object... a) throws SQLException { Long n = one(sql, r -> r.getLong(1), a); return n == null ? 0 : n; }

    @Override public synchronized void close() throws SQLException { c.close(); }
}
