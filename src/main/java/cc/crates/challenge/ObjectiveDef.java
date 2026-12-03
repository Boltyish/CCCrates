package cc.crates.challenge;

import java.util.List;

/**
 * A published weekly objective. Distinct objective ids are the unit of credit: each completion carries ONE
 * redeemable entitlement per Pacific week (a direct crate key, or one unit toward a progression claim).
 */
public record ObjectiveDef(String id, String name, String description, Tier tier, boolean combat,
                           List<Requirement> requirements, String crateId, boolean enabled, String requires) {
    public enum Tier { BASIC, ADVANCED, MAJOR }

    public record Requirement(Metric metric, int target) {
        public Requirement {
            if (target < 1) {
                throw new IllegalArgumentException("target");
            }
        }
    }

    public ObjectiveDef {
        requirements = List.copyOf(requirements);
        if (requirements.isEmpty()) {
            throw new IllegalArgumentException("objective without requirements: " + id);
        }
    }

    public boolean uses(Metric m) {
        for (Requirement r : requirements) {
            if (r.metric() == m) {
                return true;
            }
        }
        return false;
    }
}
