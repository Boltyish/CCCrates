package cc.crates.catalog;

import cc.crates.api.RewardRealm;
import java.util.List;

public record CrateDefinition(String id, String name, RewardRealm realm, boolean enabledByDefault,
                              boolean keySourceEnabledByDefault, IssuanceCap cap, String keySource,
                              boolean highTier, String sourceProvider, boolean seasonal,
                              String objectiveThreshold, String minimumPhaseAlias, List<Outcome> outcomes) {
    public CrateDefinition {
        outcomes = List.copyOf(outcomes);
    }

    /** Sum of outcome weights (always 100 for validated catalogs). */
    public int totalWeight() {
        int t = 0;
        for (Outcome o : outcomes) {
            t += o.weight();
        }
        return t;
    }

    /** True when keys come from CCCrates' own challenge tracker (no external producer). */
    public boolean internalSource() {
        return "internal".equalsIgnoreCase(sourceProvider);
    }

    public boolean daily() {
        return id.equals("daily") || id.equals("oneblock:daily");
    }
}
