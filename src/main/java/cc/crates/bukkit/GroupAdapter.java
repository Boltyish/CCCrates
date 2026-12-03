package cc.crates.bukkit;

import java.util.Optional;

/** Resolves the REAL MyWorlds inventory group of a world. Unknown or ambiguous = empty = locked. */
public interface GroupAdapter {
    Optional<String> groupOf(String worldName);

    String describe();
}
