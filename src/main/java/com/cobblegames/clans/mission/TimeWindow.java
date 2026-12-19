package com.cobblegames.clans.mission;

import com.cobblegames.clans.week.WeekCalendar;

/**
 * Pre-computed boundaries of the current week so the event hot path never touches java.time: week id, start/end and the two happy-hour windows are
 * plain longs. A new instance is built once per week (the sink swaps a volatile reference when the clock passes weekEnd).
 */
final class TimeWindow {
    final int weekId;
    final long weekStart;
    final long weekEnd;
    private final long[] happy;
    final com.cobblegames.clans.config.LiveRules.HappyWindows happySrc;

    private TimeWindow(int weekId, long weekStart, long weekEnd, long[] happy, com.cobblegames.clans.config.LiveRules.HappyWindows happySrc) {
        this.happySrc = happySrc;
        this.weekId = weekId;
        this.weekStart = weekStart;
        this.weekEnd = weekEnd;
        this.happy = happy;
    }

    static TimeWindow of(WeekCalendar cal, long now) {
        int id = cal.weekIdOf(now);
        var hw = com.cobblegames.clans.config.LiveRules.get().happy();
        return new TimeWindow(id, cal.startOf(id), cal.endOf(id), cal.happyWindows(id, hw), hw);
    }

    boolean contains(long now) { return now >= weekStart && now < weekEnd; }

    boolean happyHour(long now) {
        for (int i = 0; i + 1 < happy.length; i += 2) if (now >= happy[i] && now < happy[i + 1]) return true;
        return false;
    }

    /** Day number inside the week, 0 = Monday (a 25 h or 23 h DST day shifts at most one boundary by an hour: irrelevant for per-day caps). */
    int dayIdx(long now) { return (int) Math.max(0L, (now - weekStart) / 86_400L); }
}
