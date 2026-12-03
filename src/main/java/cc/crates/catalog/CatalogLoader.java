package cc.crates.catalog;

import cc.crates.api.RewardRealm;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads and strictly validates the canonical crate catalogs (Survival/seasonal + OneBlock). */
public final class CatalogLoader {
    public static final List<Integer> EXPECTED_WEIGHTS = List.of(28, 22, 18, 12, 9, 6, 4, 1);

    private CatalogLoader() {
    }

    public static Catalog load(Reader survival, Reader oneblock) {
        JsonObject s = new JsonParser().parse(survival).getAsJsonObject();
        JsonObject o = new JsonParser().parse(oneblock).getAsJsonObject();
        Map<String, CrateDefinition> crates = new LinkedHashMap<>();
        Set<String> highTier = new LinkedHashSet<>();
        for (JsonElement e : s.getAsJsonObject("issuance_policy").getAsJsonArray("high_tier_ids")) {
            highTier.add(e.getAsString());
        }
        for (JsonElement e : s.getAsJsonArray("crates")) {
            CrateDefinition d = parseCrate(e.getAsJsonObject(), highTier);
            if (crates.put(d.id(), d) != null) {
                throw new IllegalArgumentException("Duplicate crate id " + d.id());
            }
        }
        for (JsonElement e : o.getAsJsonArray("crates")) {
            CrateDefinition d = parseCrate(e.getAsJsonObject(), Set.of());
            if (d.realm() != RewardRealm.ONEBLOCK || !d.id().startsWith("oneblock:")) {
                throw new IllegalArgumentException("OneBlock catalog crate must be realm oneblock with oneblock: id: " + d.id());
            }
            if (crates.put(d.id(), d) != null) {
                throw new IllegalArgumentException("Duplicate crate id " + d.id());
            }
        }
        for (String id : highTier) {
            CrateDefinition d = crates.get(id);
            if (d == null || !d.highTier()) {
                throw new IllegalArgumentException("High-tier id mismatch: " + id);
            }
        }
        return new Catalog(crates);
    }

    private static CrateDefinition parseCrate(JsonObject c, Set<String> highTier) {
        String id = str(c, "id");
        RewardRealm realm = RewardRealm.parse(str(c, "realm"))
                .orElseThrow(() -> new IllegalArgumentException("Unknown realm in crate " + id));
        if (!id.matches("[a-z0-9_]+(:[a-z0-9_]+)?")) {
            throw new IllegalArgumentException("Bad crate id " + id);
        }
        List<Outcome> outcomes = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        JsonArray arr = c.getAsJsonArray("outcomes");
        int sum = 0;
        for (JsonElement oe : arr) {
            JsonObject oj = oe.getAsJsonObject();
            String oid = str(oj, "id");
            int weight = oj.get("weight").getAsInt();
            String text = str(oj, "reward");
            if (!seen.add(oid)) {
                throw new IllegalArgumentException("Duplicate outcome id " + id + "/" + oid);
            }
            List<ItemSpec> items;
            try {
                items = RewardParser.parse(text);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Crate " + id + " outcome " + oid + ": " + ex.getMessage(), ex);
            }
            outcomes.add(new Outcome(oid, weight, text, items));
            sum += weight;
        }
        if (outcomes.size() != 8) {
            throw new IllegalArgumentException("Crate " + id + " must have exactly 8 outcomes");
        }
        if (sum != 100) {
            throw new IllegalArgumentException("Crate " + id + " weights sum to " + sum);
        }
        List<Integer> weights = new ArrayList<>();
        for (Outcome o : outcomes) {
            weights.add(o.weight());
        }
        if (!weights.equals(EXPECTED_WEIGHTS)) {
            throw new IllegalArgumentException("Crate " + id + " weights deviate from 28/22/18/12/9/6/4/1");
        }
        boolean seasonal = c.has("seasonal") && c.get("seasonal").getAsBoolean();
        boolean high = c.has("high_tier") ? c.get("high_tier").getAsBoolean() : highTier.contains(id);
        return new CrateDefinition(id, str(c, "name"), realm,
                c.get("enabled_by_default").getAsBoolean(),
                c.get("key_source_enabled_by_default").getAsBoolean(),
                IssuanceCap.parse(str(c, "issuance_cap")), str(c, "key_source"), high,
                str(c, "source_provider"), seasonal,
                c.has("objective_threshold") ? str(c, "objective_threshold") : "",
                c.has("minimum_phase_alias") ? str(c, "minimum_phase_alias") : null, outcomes);
    }

    private static String str(JsonObject o, String k) {
        if (!o.has(k) || o.get(k).isJsonNull()) {
            throw new IllegalArgumentException("Missing field " + k);
        }
        return o.get(k).getAsString();
    }

    /** Immutable catalog view. */
    public static final class Catalog {
        private final Map<String, CrateDefinition> crates;

        Catalog(Map<String, CrateDefinition> crates) {
            this.crates = Collections.unmodifiableMap(new LinkedHashMap<>(crates));
        }

        public Map<String, CrateDefinition> all() {
            return crates;
        }

        public CrateDefinition get(String id) {
            return crates.get(id);
        }

        public List<CrateDefinition> forRealm(RewardRealm realm) {
            List<CrateDefinition> out = new ArrayList<>();
            for (CrateDefinition d : crates.values()) {
                if (d.realm() == realm) {
                    out.add(d);
                }
            }
            return out;
        }
    }
}
