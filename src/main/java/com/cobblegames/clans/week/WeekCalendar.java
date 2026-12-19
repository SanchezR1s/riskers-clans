package com.cobblegames.clans.week;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;

/**
 * Pure, injected ZoneId (America/Santiago). week_id = INT yyyymmdd of the Monday. The week runs Monday 00:00 to Sunday 23:59:59 local time and closes
 * on the following Monday at 00:10 (10 minutes of grace for late deltas). All arithmetic goes through LocalDate/ZonedDateTime so both Chilean DST
 * changes (which happen on Saturday night, never across a Monday) are handled by java.time; tests pin them.
 * No state, no IO: safe from any thread.
 */
public final class WeekCalendar {
    /** Grace between the end of the week and the close, in seconds. */
    public static final long CLOSE_GRACE_SECONDS = 10 * 60;
    private final ZoneId zone;

    public WeekCalendar(ZoneId zone) { this.zone = zone; }

    public ZoneId zone() { return zone; }

    /** Week id (Monday yyyymmdd) of the instant, in the calendar's zone. */
    public int weekIdOf(long epochSeconds) {
        LocalDate d = java.time.Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate();
        return toId(d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
    }

    /** Epoch seconds of Monday 00:00 local of the week. */
    public long startOf(int weekId) { return fromId(weekId).atStartOfDay(zone).toEpochSecond(); }

    /** Epoch seconds of the first instant AFTER the week (next Monday 00:00 local). */
    public long endOf(int weekId) { return startOf(next(weekId)); }

    /** Monday 00:10 local time after the week: the close time (10 min grace for late deltas). */
    public long closeAt(int weekId) {
        return fromId(next(weekId)).atStartOfDay().plusMinutes(com.cobblegames.clans.config.LiveRules.get().weekCloseDelayMin()).atZone(zone).toEpochSecond();
    }

    public int next(int weekId) { return toId(fromId(weekId).plusDays(7)); }

    public int previous(int weekId) { return toId(fromId(weekId).minusDays(7)); }

    /** Seconds until the next Monday 00:00 (the weekly reset shown in menus, "hora de Chile"). Never negative. */
    public long secondsUntilReset(long nowEpochSeconds) {
        return Math.max(0L, endOf(weekIdOf(nowEpochSeconds)) - nowEpochSeconds);
    }

    /** Epoch seconds of the given weekday and local time inside the week. */
    public long at(int weekId, DayOfWeek day, int hour, int minute) {
        LocalDate monday = fromId(weekId);
        LocalDate date = monday.plusDays(day.getValue() - DayOfWeek.MONDAY.getValue());
        return LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toEpochSecond();
    }

    /** Epoch seconds of the given weekday and minute of the day (0..1440) inside the week. */
    public long atMinute(int weekId, DayOfWeek day, int minuteOfDay) {
        LocalDate date = fromId(weekId).plusDays(day.getValue() - DayOfWeek.MONDAY.getValue());
        return date.atStartOfDay().plusMinutes(minuteOfDay).atZone(zone).toEpochSecond();
    }

    /** Happy hour windows of the week as flat {start0, end0, start1, end1, ...} epoch seconds, from the live {@code happyHourWindows}. */
    public long[] happyWindows(int weekId) {
        return happyWindows(weekId, com.cobblegames.clans.config.LiveRules.get().happy());
    }

    public long[] happyWindows(int weekId, com.cobblegames.clans.config.LiveRules.HappyWindows hw) {
        var ws = hw.windows();
        long[] out = new long[ws.size() * 2];
        for (int i = 0; i < ws.size(); i++) {
            out[2 * i] = atMinute(weekId, ws.get(i).day(), ws.get(i).startMin());
            out[2 * i + 1] = atMinute(weekId, ws.get(i).day(), ws.get(i).endMin());
        }
        return out;
    }

    public boolean isHappyHour(long epochSeconds) {
        long[] w = happyWindows(weekIdOf(epochSeconds));
        for (int i = 0; i + 1 < w.length; i += 2) if (epochSeconds >= w[i] && epochSeconds < w[i + 1]) return true;
        return false;
    }

    /** Local wall clock of an instant, for "hora de Chile" texts. */
    public ZonedDateTime local(long epochSeconds) { return java.time.Instant.ofEpochSecond(epochSeconds).atZone(zone); }

    /** Real elapsed seconds of the week (604800 normally, 1 h more or less across a DST change). */
    public long lengthSeconds(int weekId) { return Duration.ofSeconds(endOf(weekId) - startOf(weekId)).getSeconds(); }

    public static int toId(LocalDate d) { return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth(); }

    public static LocalDate fromId(int weekId) {
        return LocalDate.of(weekId / 10000, (weekId / 100) % 100, weekId % 100);
    }
}
