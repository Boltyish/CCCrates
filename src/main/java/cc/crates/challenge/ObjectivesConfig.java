package cc.crates.challenge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Owner-configurable objective, progression and meta definitions (objectives.json). */
public final class ObjectivesConfig {
    public record Progression(String crateId, ObjectiveDef.Tier tier, int count, boolean combatOnly) {
    }

    public record WeeklyMeta(String crateId, int distinct) {
    }

    public record MonthlyMeta(String crateId, int distinctWeeks) {
    }

    public record MysteryMeta(String crateId, List<String> pool) {
    }

    private final Map<String, ObjectiveDef> objectives;
    private final List<Progression> progressions;
    private final WeeklyMeta weekly;
    private final MonthlyMeta monthly;
    private final MysteryMeta mystery;

    private ObjectivesConfig(Map<String, ObjectiveDef> o, List<Progression> p, WeeklyMeta w, MonthlyMeta m, MysteryMeta my) {
        this.objectives = o;
        this.progressions = p;
        this.weekly = w;
        this.monthly = m;
        this.mystery = my;
    }

    public static ObjectivesConfig load(Reader reader, java.util.function.Predicate<String> crateExists) {
        JsonObject root = new JsonParser().parse(reader).getAsJsonObject();
        Map<String, ObjectiveDef> objs = new LinkedHashMap<>();
        for (JsonElement e : root.getAsJsonArray("objectives")) {
            JsonObject o = e.getAsJsonObject();
            List<ObjectiveDef.Requirement> reqs = new ArrayList<>();
            for (JsonElement r : o.getAsJsonArray("requirements")) {
                JsonObject ro = r.getAsJsonObject();
                reqs.add(new ObjectiveDef.Requirement(Metric.valueOf(ro.get("metric").getAsString()), ro.get("target").getAsInt()));
            }
            String crate = o.has("crate") && !o.get("crate").isJsonNull() ? o.get("crate").getAsString() : null;
            if (crate != null && !crateExists.test(crate)) {
                throw new IllegalArgumentException("Objective " + o.get("id").getAsString() + " references unknown crate " + crate);
            }
            ObjectiveDef d = new ObjectiveDef(o.get("id").getAsString(), o.get("name").getAsString(),
                    o.has("description") ? o.get("description").getAsString() : "",
                    ObjectiveDef.Tier.valueOf(o.get("tier").getAsString()),
                    o.has("combat") && o.get("combat").getAsBoolean(), reqs, crate,
                    !o.has("enabled") || o.get("enabled").getAsBoolean(),
                    o.has("requires") && !o.get("requires").isJsonNull() ? o.get("requires").getAsString() : null);
            if (objs.put(d.id(), d) != null) {
                throw new IllegalArgumentException("Duplicate objective " + d.id());
            }
            if (d.id().startsWith("__")) {
                throw new IllegalArgumentException("Reserved objective id " + d.id());
            }
        }
        List<Progression> progs = new ArrayList<>();
        JsonArray pa = root.getAsJsonArray("progression");
        if (pa != null) {
            for (JsonElement e : pa) {
                JsonObject p = e.getAsJsonObject();
                String crate = p.get("crate").getAsString();
                if (!crateExists.test(crate)) {
                    throw new IllegalArgumentException("Progression references unknown crate " + crate);
                }
                progs.add(new Progression(crate, ObjectiveDef.Tier.valueOf(p.get("tier").getAsString()), p.get("count").getAsInt(),
                        p.has("combat") && p.get("combat").getAsBoolean()));
            }
        }
        JsonObject meta = root.getAsJsonObject("meta");
        WeeklyMeta w = new WeeklyMeta(meta.getAsJsonObject("weekly").get("crate").getAsString(),
                meta.getAsJsonObject("weekly").get("distinct").getAsInt());
        MonthlyMeta m = new MonthlyMeta(meta.getAsJsonObject("monthly").get("crate").getAsString(),
                meta.getAsJsonObject("monthly").get("distinctWeeks").getAsInt());
        List<String> pool = new ArrayList<>();
        for (JsonElement e : meta.getAsJsonObject("mystery").getAsJsonArray("pool")) {
            String id = e.getAsString();
            if (!objs.containsKey(id)) {
                throw new IllegalArgumentException("Mystery pool references unknown objective " + id);
            }
            pool.add(id);
        }
        MysteryMeta my = new MysteryMeta(meta.getAsJsonObject("mystery").get("crate").getAsString(), pool);
        for (String c : List.of(w.crateId(), m.crateId(), my.crateId())) {
            if (!crateExists.test(c)) {
                throw new IllegalArgumentException("Meta references unknown crate " + c);
            }
        }
        return new ObjectivesConfig(objs, progs, w, m, my);
    }

    public Map<String, ObjectiveDef> objectives() {
        return objectives;
    }

    public List<Progression> progressions() {
        return progressions;
    }

    public WeeklyMeta weekly() {
        return weekly;
    }

    public MonthlyMeta monthly() {
        return monthly;
    }

    public MysteryMeta mystery() {
        return mystery;
    }
}
