package cc.crates.integration;

import cc.crates.api.spi.OneBlockAdapter;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.ItemSpec;
import cc.crates.service.Settings;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Locks a whole OneBlock crate unless the player's island verifiably reached every phase the crate (and every item in
 * it) needs. No silent rerolls and no partial unlocks: either the crate opens with its full odds table or it stays locked.
 * Survival crates are never touched by this policy.
 */
public final class OneBlockPolicy {
    private OneBlockPolicy() {
    }

    /** @return empty if the crate may open; otherwise the player-visible lock reason */
    public static Optional<String> lockReason(CrateDefinition crate, Settings settings, OneBlockAdapter adapter, UUID account) {
        if (adapter == null) {
            return Optional.of("OneBlock is not installed or enabled yet");
        }
        boolean healthy;
        try {
            healthy = adapter.spiVersion() == OneBlockAdapter.SPI_VERSION && adapter.isHealthy();
        } catch (RuntimeException | LinkageError e) {
            healthy = false;
        }
        if (!healthy) {
            return Optional.of("OneBlock integration is unavailable or incompatible");
        }
        Optional<String> phase;
        try {
            phase = adapter.verifiedIslandPhase(account);
        } catch (RuntimeException | LinkageError e) {
            return Optional.of("OneBlock could not verify your island");
        }
        if (phase.isEmpty()) {
            return Optional.of("Your island membership or phase could not be verified");
        }
        List<String> order = settings.phaseOrder();
        int current = indexOfPhase(settings, order, phase.get());
        if (current < 0) {
            return Optional.of("Island phase is not mapped in CCCrates config (oneblock.phases)");
        }
        String needed = crate.minimumPhaseAlias();
        Optional<String> r = require(settings, order, current, needed, "this crate");
        if (r.isPresent()) {
            return r;
        }
        // every item in every outcome must also be unlocked, otherwise the whole crate stays locked
        for (var outcome : crate.outcomes()) {
            for (ItemSpec s : outcome.items()) {
                String alias = settings.itemPhaseRequirements().get(s.material());
                if (alias != null && !alias.isBlank()) {
                    Optional<String> ir = require(settings, order, current, alias, s.material());
                    if (ir.isPresent()) {
                        return ir;
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> require(Settings settings, List<String> order, int current, String alias, String what) {
        if (alias == null || alias.isBlank()) {
            return Optional.empty();
        }
        int idx = order.indexOf(alias);
        String mapped = settings.phaseAliases().get(alias);
        if (idx < 0 || mapped == null || mapped.isBlank()) {
            return Optional.of("Phase '" + alias + "' for " + what + " is not mapped in CCCrates config");
        }
        if (current < idx) {
            return Optional.of("Locked until your island reaches the " + alias.replace('_', ' ') + " phase");
        }
        return Optional.empty();
    }

    private static int indexOfPhase(Settings settings, List<String> order, String actualPhase) {
        for (int i = 0; i < order.size(); i++) {
            String mapped = settings.phaseAliases().get(order.get(i));
            if (mapped != null && !mapped.isBlank() && mapped.equals(actualPhase)) {
                return i;
            }
        }
        return -1;
    }
}
