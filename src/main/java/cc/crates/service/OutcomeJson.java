package cc.crates.service;

import cc.crates.catalog.ItemSpec;
import cc.crates.catalog.Outcome;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable snapshot of a selected outcome, stored with the opening so later catalog edits never change a persisted prize. */
public final class OutcomeJson {
    private OutcomeJson() {
    }

    public static String toJson(Outcome o) {
        JsonObject j = new JsonObject();
        j.addProperty("id", o.id());
        j.addProperty("weight", o.weight());
        j.addProperty("description", o.description());
        JsonArray items = new JsonArray();
        for (ItemSpec s : o.items()) {
            JsonObject i = new JsonObject();
            i.addProperty("material", s.material());
            i.addProperty("amount", s.amount());
            JsonObject e = new JsonObject();
            for (Map.Entry<String, Integer> en : s.enchants().entrySet()) {
                e.addProperty(en.getKey(), en.getValue());
            }
            i.add("enchants", e);
            if (s.potionType() != null) {
                i.addProperty("potionType", s.potionType());
            }
            i.addProperty("upgraded", s.upgraded());
            if (s.displayName() != null) {
                i.addProperty("displayName", s.displayName());
            }
            if (s.special() != null) {
                i.addProperty("special", s.special());
            }
            items.add(i);
        }
        j.add("items", items);
        return j.toString();
    }

    public static Outcome fromJson(String json) {
        JsonObject j = new JsonParser().parse(json).getAsJsonObject();
        List<ItemSpec> items = new ArrayList<>();
        for (JsonElement el : j.getAsJsonArray("items")) {
            JsonObject i = el.getAsJsonObject();
            Map<String, Integer> ench = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> en : i.getAsJsonObject("enchants").entrySet()) {
                ench.put(en.getKey(), en.getValue().getAsInt());
            }
            items.add(new ItemSpec(i.get("material").getAsString(), i.get("amount").getAsInt(), ench,
                    i.has("potionType") ? i.get("potionType").getAsString() : null,
                    i.get("upgraded").getAsBoolean(),
                    i.has("displayName") ? i.get("displayName").getAsString() : null,
                    i.has("special") ? i.get("special").getAsString() : null));
        }
        return new Outcome(j.get("id").getAsString(), j.get("weight").getAsInt(), j.get("description").getAsString(), items);
    }
}
