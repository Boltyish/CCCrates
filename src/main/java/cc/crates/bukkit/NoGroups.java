package cc.crates.bukkit;

import java.util.Optional;

/** Unknown inventory groups: everything stays locked. */
public final class NoGroups implements GroupAdapter {
    @Override
    public Optional<String> groupOf(String worldName) {
        return Optional.empty();
    }

    @Override
    public String describe() {
        return "NONE (everything locked)";
    }
}
