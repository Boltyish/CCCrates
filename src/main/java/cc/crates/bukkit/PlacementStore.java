package cc.crates.bukkit;

import cc.crates.api.RewardRealm;
import cc.crates.db.Database;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Physical crate blocks the owner placed (never auto-provisioned). Persisted in SQLite and cached for the main thread.
 * A placement exists only in a verified world of its crate's realm; the world is stored by UUID.
 */
public final class PlacementStore {
    public record Key(UUID world, int x, int y, int z) {
    }

    public record Placement(Key key, RewardRealm realm, String crateId) {
    }

    private final Database db;
    private final LongSupplier millis;
    private final Map<Key, Placement> cache = new ConcurrentHashMap<>();

    public PlacementStore(Database db, LongSupplier millis) {
        this.db = db;
        this.millis = millis;
    }

    public CompletableFuture<Integer> load() {
        return db.submit(c -> {
            List<Placement> all = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT realm,world,x,y,z,crate_id FROM placements");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        RewardRealm realm = RewardRealm.parse(rs.getString(1)).orElseThrow(IllegalArgumentException::new);
                        UUID world = UUID.fromString(rs.getString(2));
                        all.add(new Placement(new Key(world, rs.getInt(3), rs.getInt(4), rs.getInt(5)), realm, rs.getString(6)));
                    } catch (IllegalArgumentException ignored) {
                        // a malformed row is ignored (fail closed): it simply never matches a block
                    }
                }
            }
            cache.clear();
            for (Placement p : all) {
                cache.put(p.key(), p);
            }
            return all.size();
        });
    }

    public Placement at(UUID world, int x, int y, int z) {
        return cache.get(new Key(world, x, y, z));
    }

    public List<Placement> all() {
        return List.copyOf(cache.values());
    }

    public CompletableFuture<Boolean> add(Placement p, String actor) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR IGNORE INTO placements(realm,world,x,y,z,crate_id,created_by,created_at) VALUES(?,?,?,?,?,?,?,?)")) {
                ps.setString(1, p.realm().id());
                ps.setString(2, p.key().world().toString());
                ps.setInt(3, p.key().x());
                ps.setInt(4, p.key().y());
                ps.setInt(5, p.key().z());
                ps.setString(6, p.crateId());
                ps.setString(7, actor);
                ps.setLong(8, millis.getAsLong());
                boolean inserted = ps.executeUpdate() == 1;
                if (inserted) {
                    cache.put(p.key(), p);
                }
                return inserted;
            }
        });
    }

    public CompletableFuture<Boolean> remove(Key key) {
        return db.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM placements WHERE world=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, key.world().toString());
                ps.setInt(2, key.x());
                ps.setInt(3, key.y());
                ps.setInt(4, key.z());
                boolean removed = ps.executeUpdate() == 1;
                cache.remove(key);
                return removed;
            }
        });
    }
}
