package cc.crates.service;

import cc.crates.api.RewardRealm;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.IssuanceCap;
import cc.crates.util.PacificTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Computes every cap rule that applies to a key grant. Caps count GRANTS (never openings and never decrease on
 * redemption, admin removal or rollback), so no alternate source can mint extra keys.
 */
public final class CapPolicy {
    public record Rule(String ruleKey, String periodKey, int limit, String label) {
    }

    private CapPolicy() {
    }

    /**
     * @throws IllegalArgumentException when the crate's cap period needs a scope id (event/season/milestone) and none was given
     */
    public static List<Rule> rules(CrateDefinition crate, String scopeId, Instant now, Settings.Caps caps) {
        List<Rule> rules = new ArrayList<>();
        IssuanceCap cap = crate.cap();
        rules.add(new Rule("crate:" + crate.id(), period(cap.unit(), scopeId, now), cap.limit(), crate.name() + " " + cap));
        String week = PacificTime.weekKey(now);
        if (crate.realm() == RewardRealm.SURVIVAL && !crate.seasonal() && !crate.daily()) {
            rules.add(new Rule("agg:survival_regular", week, caps.survivalWeeklyAggregate(),
                    "regular Survival keys " + caps.survivalWeeklyAggregate() + "/week"));
            if (crate.highTier()) {
                rules.add(new Rule("agg:survival_high_tier", week, caps.survivalWeeklyHighTier(),
                        "high-tier Survival keys " + caps.survivalWeeklyHighTier() + "/week"));
            }
        }
        if (crate.realm() == RewardRealm.ONEBLOCK && caps.oneblockOrdinaryCrates().contains(crate.id())) {
            rules.add(new Rule("agg:oneblock_ordinary", week, caps.oneblockWeeklyOrdinary(),
                    "OneBlock themed keys " + caps.oneblockWeeklyOrdinary() + "/week"));
        }
        return rules;
    }

    /** The one rule of a producer with its own allowance. It is counted apart, so it neither uses nor fills the normal caps. */
    public static List<Rule> separate(CrateDefinition crate, String producer, int limit, Instant now) {
        return List.of(new Rule("producer:" + producer + ":" + crate.id(), PacificTime.weekKey(now), limit,
                producer + " " + crate.name() + " keys " + limit + "/week"));
    }

    static String period(IssuanceCap.Unit unit, String scopeId, Instant now) {
        switch (unit) {
            case WEEK:
                return PacificTime.weekKey(now);
            case MONTH:
                return PacificTime.monthKey(now);
            case LIFETIME:
                return "L";
            case EVENT:
                return "E:" + requireScope(unit, scopeId);
            case SEASON:
                return "S:" + requireScope(unit, scopeId);
            case MILESTONE:
                return "MS:" + requireScope(unit, scopeId);
            default:
                throw new IllegalStateException();
        }
    }

    private static String requireScope(IssuanceCap.Unit unit, String scopeId) {
        if (scopeId == null || scopeId.isBlank()) {
            throw new IllegalArgumentException("This crate's cap is per " + unit.name().toLowerCase() + "; a scopeId is required");
        }
        return scopeId;
    }
}
