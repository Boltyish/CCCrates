package cc.rewards;

import java.time.*;
import java.time.temporal.ChronoUnit;

/** Per-realm fixed epoch and persisted account slot. Does not depend on playtime or other accounts. */
public final class WeeklyRotation {
    public static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");
    private WeeklyRotation() {}
    public static long weekIndex(LocalDate epochMonday, Instant now) {
        if (epochMonday.getDayOfWeek() != DayOfWeek.MONDAY) throw new IllegalArgumentException("Epoch must be a Monday");
        LocalDate local = now.atZone(ZONE).toLocalDate();
        return Math.floorDiv(ChronoUnit.DAYS.between(epochMonday, local), 7);
    }
    public static int rotation(long week, int slot) {
        if (slot < 0 || slot >= 100 || week < 0) throw new IllegalArgumentException("Invalid week or slot");
        return 1 + Math.floorMod(37 * Math.floorMod(week, 100) + slot, 100);
    }
    public static boolean isUnlocked(int day, Instant now) {
        return day >= 1 && day <= 7 && day <= now.atZone(ZONE).getDayOfWeek().getValue();
    }
}
