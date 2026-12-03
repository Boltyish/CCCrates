package cc.crates.api.spi;

import java.util.List;

/** Versioned, player-facing release notes for CCUpdates. Only SHIPPED behaviour is listed; nothing unreleased or sensitive. */
public interface ChangelogProvider {
    int SPI_VERSION = 1;

    String pluginName();

    String version();

    /** Player-facing lines for this release. */
    List<String> playerNotes();
}
