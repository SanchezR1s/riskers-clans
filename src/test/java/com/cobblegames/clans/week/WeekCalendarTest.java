package com.cobblegames.clans.week;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

class WeekCalendarTest {
    private static final ZoneId CL = ZoneId.of("America/Santiago");
    private final WeekCalendar cal = new WeekCalendar(CL);

    private static long at(int y, int mo, int d, int h, int mi, int s) {
        return LocalDateTime.of(y, mo, d, h, mi, s).atZone(CL).toEpochSecond();
    }

    @Test
    void weekIdIsTheMondayOfTheWeek() {
        // 2026-10-21 is a Wednesday, the Monday is 2026-10-19
        assertEquals(20261019, cal.weekIdOf(at(2026, 10, 21, 12, 0, 0)));
        assertEquals(20261019, cal.weekIdOf(at(2026, 10, 19, 0, 0, 0)));
        assertEquals(20261019, cal.weekIdOf(at(2026, 10, 25, 23, 59, 59)));
        assertEquals(20261026, cal.weekIdOf(at(2026, 10, 26, 0, 0, 0)));
        assertEquals(20261012, cal.weekIdOf(at(2026, 10, 18, 23, 59, 59)));
    }

    @Test
    void nextAndPreviousCrossMonthsAndYears() {
        assertEquals(20261026, cal.next(20261019));
        assertEquals(20261102, cal.next(20261026));
        assertEquals(20270104, cal.next(20261228));
        assertEquals(20261221, cal.previous(20261228));
        assertEquals(20261228, cal.previous(20270104));
    }

    @Test
    void closeIsMondayZeroTenLocal() {
        long close = cal.closeAt(20261019);
        ZonedDateTime z = cal.local(close);
        assertEquals(26, z.getDayOfMonth());
        assertEquals(0, z.getHour());
        assertEquals(10, z.getMinute());
        assertEquals(cal.endOf(20261019) + 600, close);
    }

    @Test
    void dstEndsInAprilWeekIsOneHourLonger() {
        // Chile leaves summer time on the first Saturday of April at 24:00 (clocks back one hour): week of Mon 2026-03-30
        assertEquals(7 * 86_400L + 3_600L, cal.lengthSeconds(20260330));
        // closing still lands on Monday 00:10 local
        ZonedDateTime z = cal.local(cal.closeAt(20260330));
        assertEquals(6, z.getDayOfMonth());
        assertEquals(4, z.getMonthValue());
        assertEquals(0, z.getHour());
        assertEquals(10, z.getMinute());
        // Sunday 23:59:59 of that long week still belongs to it, Monday 00:00:00 to the next
        assertEquals(20260330, cal.weekIdOf(at(2026, 4, 5, 23, 59, 59)));
        assertEquals(20260406, cal.weekIdOf(at(2026, 4, 6, 0, 0, 0)));
    }

    @Test
    void dstStartsInSeptemberWeekIsOneHourShorter() {
        // Chile enters summer time on the first Saturday of September at 24:00 (clocks forward): week of Mon 2026-08-31
        assertEquals(7 * 86_400L - 3_600L, cal.lengthSeconds(20260831));
        ZonedDateTime z = cal.local(cal.closeAt(20260831));
        assertEquals(7, z.getDayOfMonth());
        assertEquals(9, z.getMonthValue());
        assertEquals(0, z.getHour());
        assertEquals(10, z.getMinute());
        assertEquals(20260831, cal.weekIdOf(at(2026, 9, 6, 23, 59, 59)));
        assertEquals(20260907, cal.weekIdOf(at(2026, 9, 7, 0, 0, 0)));
    }

    @Test
    void secondsUntilResetCountsToMondayMidnight() {
        long sunday2359 = at(2026, 10, 25, 23, 59, 0);
        assertEquals(60L, cal.secondsUntilReset(sunday2359));
        long monday = at(2026, 10, 26, 0, 0, 0);
        assertEquals(7 * 86_400L, cal.secondsUntilReset(monday));
    }

    @Test
    void happyWindowsAreSaturdayEveningAndSundayNoon() {
        long[] w = cal.happyWindows(20261019);
        assertEquals(at(2026, 10, 24, 18, 0, 0), w[0]);
        assertEquals(at(2026, 10, 24, 20, 0, 0), w[1]);
        assertEquals(at(2026, 10, 25, 12, 0, 0), w[2]);
        assertEquals(at(2026, 10, 25, 14, 0, 0), w[3]);
        assertTrue(cal.isHappyHour(at(2026, 10, 24, 19, 59, 59)));
        assertFalse(cal.isHappyHour(at(2026, 10, 24, 20, 0, 0)));
        assertTrue(cal.isHappyHour(at(2026, 10, 25, 12, 0, 0)));
        assertFalse(cal.isHappyHour(at(2026, 10, 25, 11, 59, 59)));
        assertFalse(cal.isHappyHour(at(2026, 10, 21, 19, 0, 0)));
    }
}
