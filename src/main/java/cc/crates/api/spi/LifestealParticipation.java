package cc.crates.api.spi;

import java.util.UUID;

/** Future CCLifesteal service: whether the account is a verified active Lifesteal participant. Absent = Lifesteal crate source stays locked. */
public interface LifestealParticipation {
    int SPI_VERSION = 1;

    int spiVersion();

    boolean isHealthy();

    boolean isActiveParticipant(UUID account);
}
