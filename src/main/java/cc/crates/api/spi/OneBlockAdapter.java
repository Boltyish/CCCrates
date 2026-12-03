package cc.crates.api.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * Future CCOneBlock service (register with the ServicesManager). CCCrates only opens OneBlock crates when this
 * adapter is present, reports healthy, and verifies island membership/phase for the account. Never implemented by CCCrates.
 */
public interface OneBlockAdapter {
    int SPI_VERSION = 1;

    int spiVersion();

    boolean isHealthy();

    /**
     * The actual phase id of the island the account is verifiably a member of AND currently standing on, or empty if
     * membership/phase cannot be verified. Empty keeps every OneBlock crate locked.
     */
    Optional<String> verifiedIslandPhase(UUID account);
}
