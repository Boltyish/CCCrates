package cc.crates.catalog;

import java.util.Locale;

/** Per-crate key issuance cap parsed from the canonical catalog text ("4/week", "1 lifetime", ...). */
public record IssuanceCap(int limit, Unit unit) {
    public enum Unit {
        WEEK(false), MONTH(false), EVENT(true), SEASON(true), LIFETIME(false), MILESTONE(true);

        private final boolean needsScope;

        Unit(boolean needsScope) {
            this.needsScope = needsScope;
        }

        /** True when the cap period is identified by a producer-supplied scope id (event/season/milestone). */
        public boolean needsScope() {
            return needsScope;
        }
    }

    public IssuanceCap {
        if (limit < 1) {
            throw new IllegalArgumentException("cap limit");
        }
    }

    public static IssuanceCap parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("Missing cap");
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        try {
            if (t.matches("\\d+/(week|month|event|season)")) {
                String[] p = t.split("/");
                return new IssuanceCap(Integer.parseInt(p[0]), Unit.valueOf(p[1].toUpperCase(Locale.ROOT)));
            }
            if (t.matches("\\d+ lifetime per configured milestone")) {
                return new IssuanceCap(Integer.parseInt(t.split(" ")[0]), Unit.MILESTONE);
            }
            if (t.matches("\\d+ lifetime")) {
                return new IssuanceCap(Integer.parseInt(t.split(" ")[0]), Unit.LIFETIME);
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Unparseable cap: " + text, e);
        }
        throw new IllegalArgumentException("Unparseable cap: " + text);
    }

    @Override
    public String toString() {
        return switch (unit) {
            case LIFETIME -> limit + " lifetime";
            case MILESTONE -> limit + " lifetime per milestone";
            default -> limit + "/" + unit.name().toLowerCase(Locale.ROOT);
        };
    }
}
