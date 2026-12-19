package com.cobblegames.clans.sync;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.time.DayOfWeek;

/**
 * week_id = INT yyyymmdd of the MONDAY of the week in the configured zone (design 4). Pure; the sync service only needs it to pick which
 * week's missions to show, so it deliberately does not depend on the week module's WeekCalendar.
 */
public final class WeekIds {
    private WeekIds() {}

    public static int current(long epochSeconds, ZoneId zone) {
        LocalDate d = Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate();
        return toId(d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
    }

    /** The Monday one week earlier. */
    public static int previous(int weekId) {
        return toId(fromId(weekId).minus(7, ChronoUnit.DAYS));
    }

    public static int toId(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    public static LocalDate fromId(int weekId) {
        return LocalDate.of(weekId / 10000, (weekId / 100) % 100, weekId % 100);
    }
}
