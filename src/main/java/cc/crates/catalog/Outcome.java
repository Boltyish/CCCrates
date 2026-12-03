package cc.crates.catalog;

import java.util.List;

/** One weighted prize. The bundle is parsed from the canonical human-readable description, never silently changed. */
public record Outcome(String id, int weight, String description, List<ItemSpec> items) {
    public Outcome {
        items = List.copyOf(items);
    }
}
