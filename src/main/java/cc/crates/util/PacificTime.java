package cc.crates.util;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/** Calendar math in America/Los_Angeles using LocalDate (DST-safe; never 604800-second intervals). */
public final class PacificTime {
    public static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");

    private PacificTime() {
    }

    public static LocalDate today(Instant now) {
        return now.atZone(ZONE).toLocalDate();
    }

    /** Monday (Pacific) that starts the calendar week containing {@code now}. */
    public static LocalDate weekStart(Instant now) {
        return today(now).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** Stable week period key, e.g. {@code W2026-12-07}. */
    public static String weekKey(Instant now) {
        return "W" + weekStart(now);
    }

    public static String monthKey(Instant now) {
        LocalDate d = today(now);
        return String.format("M%04d-%02d", d.getYear(), d.getMonthValue());
    }

    /** Instant the given week ends (next Monday 00:00 Pacific). */
    public static Instant weekEnd(Instant now) {
        return weekStart(now).plusDays(7).atStartOfDay(ZONE).toInstant();
    }
}
