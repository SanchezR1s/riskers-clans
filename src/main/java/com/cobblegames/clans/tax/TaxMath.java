package com.cobblegames.clans.tax;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanState;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/**
 * Pure functions (design 6.9). Unit-tested without a DB. No clock, no IO: every time input is passed in.
 * <p>Tax formula (owner-halved 10-24): {@code base(level) + taxPerMember x N}, with {@code N = max(3, max(openingN, closingN))}.
 * The base values come from {@code clan_settings.taxBase} (table 6.7: L1 10.000 ... L5 45.000, already halved) and the per-member rate
 * from {@code clan_settings.taxPerMember} (default 2.000). There is NO accumulated debt: the amount due is always the tax of ONE week.
 */
public final class TaxMath {
    private TaxMath() {}

    /** A clan is billed for at least this many members (a duo or a trio pays like three). */
    public static final int MIN_BILLED_MEMBERS = 3;
    /** The 4th unpaid close is the disband point (design 6.9, confirmed by the owner 10-24). */
    public static final int UNPAID_DISBAND_AT = 4;
    public static final long WEEK_SECONDS = 7L * 24 * 3600;
    /** One tax pause per clan every 12 weeks (design 6.7). */
    public static final long PAUSE_COOLDOWN_SECONDS = 12L * WEEK_SECONDS;

    /** Outcome of registering one more unpaid close. */
    public record MissTransition(ClanState state, boolean disband, boolean flagStaff) {}

    /** impuesto(T) = base(level) + perMember x N, N = max(3, max(openingN, closingN)). Never negative. */
    public static long amountDue(ClanSettings s, int level, int openingN, int closingN) {
        long n = Math.max(com.cobblegames.clans.config.LiveRules.get().taxMinBilled(), Math.max(openingN, closingN));
        long base = Math.max(0L, s.taxBase(level));
        long per = Math.max(0L, s.taxPerMember());
        return base + per * n;
    }

    /** 0 ACTIVE, 1 GRACE, 2-3 FROZEN, 4+ DISBANDED (disband only when autoDisband). */
    public static ClanState stateFor(int unpaidWeeks) {
        if (unpaidWeeks <= 0) return ClanState.ACTIVE;
        if (unpaidWeeks == 1) return ClanState.GRACE;
        if (unpaidWeeks < com.cobblegames.clans.config.LiveRules.get().taxDisbandAt()) return ClanState.FROZEN;
        return ClanState.DISBANDED;
    }

    /**
     * State after a missed close. At the 4th miss the clan is disbanded only when {@code autoDisband}; otherwise it stays FROZEN and
     * staff is flagged (first two beta weeks, design 6.9).
     */
    public static MissTransition afterMiss(int unpaidWeeksAfter, boolean autoDisband) {
        ClanState st = stateFor(unpaidWeeksAfter);
        if (st != ClanState.DISBANDED) return new MissTransition(st, false, false);
        if (autoDisband) return new MissTransition(ClanState.DISBANDED, true, false);
        return new MissTransition(ClanState.FROZEN, false, true);
    }

    /**
     * Splits an amount: taxes spend bank_prize first then bank_dep.
     * @return {fromPrize, fromDep}, or null when {@code bankPrize + bankDep} cannot cover it (or amount is negative).
     */
    public static long[] splitTax(long amount, long bankPrize, long bankDep) {
        if (amount < 0) return null;
        long prize = Math.max(0L, bankPrize);
        long dep = Math.max(0L, bankDep);
        if (amount > prize + dep) return null;
        long fromPrize = Math.min(amount, prize);
        return new long[]{fromPrize, amount - fromPrize};
    }

    /** week_id of the Monday (INT yyyymmdd) that contains the instant, in the given zone (America/Santiago). */
    public static int weekIdOf(long epochSeconds, ZoneId zone) {
        LocalDate d = Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate();
        return idOf(d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
    }

    /** week_id of the Monday seven days earlier. */
    public static int previousWeek(int weekId) {
        return idOf(dateOf(weekId).minusWeeks(1));
    }

    /** week_id of the Monday seven days later. */
    public static int nextWeek(int weekId) {
        return idOf(dateOf(weekId).plusWeeks(1));
    }

    static LocalDate dateOf(int weekId) {
        return LocalDate.of(weekId / 10000, (weekId / 100) % 100, weekId % 100);
    }

    static int idOf(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    /** End of the founding season: {@code createdAt + founderWeeks weeks} (stored in clans.tax_holiday_until). */
    public static long founderHolidayEnd(long createdAt, long founderWeeks) {
        return createdAt + Math.max(0L, founderWeeks) * WEEK_SECONDS;
    }

    /** True when the clan may spend its tax pause now (never used, or last used at least 12 weeks ago). */
    public static boolean pauseAvailable(long now, long pauseUsedAt) {
        return pauseUsedAt <= 0 || now - pauseUsedAt >= com.cobblegames.clans.config.LiveRules.get().taxPauseCooldownS();
    }

    /**
     * New tax_holiday_until for a pause requested at {@code now}: it covers exactly the next weekly close (closes are 7 days apart, so
     * {@code now + 7 days} skips one close and never two).
     */
    public static long pauseUntil(long now, long currentHolidayUntil) {
        return Math.max(currentHolidayUntil, now + WEEK_SECONDS);
    }

    /** Slack after a close instant: the close runs a few seconds/minutes after 00:10 but must never reach the NEXT close. */
    static final long CLOSE_SLACK_SECONDS = 1800L;

    /** First weekly close (Monday 00:10 local) strictly after {@code now}. Calendar-aware, so DST weeks of 7d+-1h are exact. */
    public static long nextCloseAfter(long now, com.cobblegames.clans.week.WeekCalendar cal) {
        int cur = cal.weekIdOf(now);
        long justClosing = cal.closeAt(cal.previous(cur));   // Monday 00:10 of THIS week: still ahead between 00:00 and 00:10
        return justClosing > now ? justClosing : cal.closeAt(cur);
    }

    /** Pause that skips exactly the next close, whatever the DST shift of the week. */
    public static long pauseUntil(long now, long currentHolidayUntil, com.cobblegames.clans.week.WeekCalendar cal) {
        return Math.max(currentHolidayUntil, nextCloseAfter(now, cal) + CLOSE_SLACK_SECONDS);
    }

    /** Founding season that skips exactly the next {@code founderWeeks} closes. */
    public static long founderHolidayEnd(long createdAt, long founderWeeks, com.cobblegames.clans.week.WeekCalendar cal) {
        long n = Math.max(0L, founderWeeks);
        if (n == 0L) return createdAt;
        int w = cal.weekIdOf(createdAt);
        long first = nextCloseAfter(createdAt, cal);
        // the first close belongs to week w (or the previous one); each further close is the following week's
        int closing = first == cal.closeAt(cal.previous(w)) ? cal.previous(w) : w;
        for (long i = 1; i < n; i++) closing = cal.next(closing);
        return cal.closeAt(closing) + CLOSE_SLACK_SECONDS;
    }

    /** A close at {@code now} is skipped while the holiday/pause is still running. */
    public static boolean inHoliday(long now, long holidayUntil) {
        return holidayUntil > now;
    }
}
