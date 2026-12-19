package com.cobblegames.clans.tax;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanState;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaxMathTest {
    private static final ClanSettings DEFAULTS = ClanSettings.defaults();
    private static final ZoneId CL = ZoneId.of("America/Santiago");

    @Test
    void designExamplesWithHalvedValues() {
        // 10 members, L1 = 10.000 + 2.000 x 10 = 30.000 (design 6.7)
        assertEquals(30_000L, TaxMath.amountDue(DEFAULTS, 1, 10, 10));
        // 30 members, L5 = 45.000 + 60.000 = 105.000
        assertEquals(105_000L, TaxMath.amountDue(DEFAULTS, 5, 30, 30));
        // duo L1 is billed as three: 10.000 + 6.000 = 16.000
        assertEquals(16_000L, TaxMath.amountDue(DEFAULTS, 1, 2, 2));
    }

    @Test
    void billedMembersIsTheMaxOfOpeningAndClosing() {
        assertEquals(10_000L + 2_000L * 12, TaxMath.amountDue(DEFAULTS, 1, 12, 5));
        assertEquals(10_000L + 2_000L * 12, TaxMath.amountDue(DEFAULTS, 1, 5, 12));
        assertEquals(10_000L + 2_000L * 3, TaxMath.amountDue(DEFAULTS, 1, 0, 0));
    }

    @Test
    void rateComesFromSettings() {
        ClanSettings s = new ClanSettings(Map.of("taxPerMember", "1000", "taxBase", "100,200,300,400,500"));
        assertEquals(200L + 1000L * 4, TaxMath.amountDue(s, 2, 4, 4));
    }

    @Test
    void stateLadder() {
        assertEquals(ClanState.ACTIVE, TaxMath.stateFor(0));
        assertEquals(ClanState.GRACE, TaxMath.stateFor(1));
        assertEquals(ClanState.FROZEN, TaxMath.stateFor(2));
        assertEquals(ClanState.FROZEN, TaxMath.stateFor(3));
        assertEquals(ClanState.DISBANDED, TaxMath.stateFor(4));
        assertEquals(ClanState.DISBANDED, TaxMath.stateFor(9));
    }

    @Test
    void fourthMissDisbandsOnlyWithAutoDisband() {
        TaxMath.MissTransition off = TaxMath.afterMiss(4, false);
        assertEquals(ClanState.FROZEN, off.state());
        assertFalse(off.disband());
        assertTrue(off.flagStaff());
        TaxMath.MissTransition on = TaxMath.afterMiss(4, true);
        assertEquals(ClanState.DISBANDED, on.state());
        assertTrue(on.disband());
        assertFalse(on.flagStaff());
        assertEquals(ClanState.GRACE, TaxMath.afterMiss(1, true).state());
        assertFalse(TaxMath.afterMiss(3, true).disband());
    }

    @Test
    void taxSpendsPrizeFirstThenDeposits() {
        assertArrayEquals(new long[]{10_000, 20_000}, TaxMath.splitTax(30_000, 10_000, 40_000));
        assertArrayEquals(new long[]{5_000, 0}, TaxMath.splitTax(5_000, 10_000, 40_000));
        assertArrayEquals(new long[]{0, 7_000}, TaxMath.splitTax(7_000, 0, 7_000));
        assertArrayEquals(new long[]{0, 0}, TaxMath.splitTax(0, 0, 0));
        assertNull(TaxMath.splitTax(30_001, 10_000, 20_000));
        assertNull(TaxMath.splitTax(-1, 10, 10));
    }

    @Test
    void weekIdIsTheMondayInSantiago() {
        // Monday 2026-10-26 00:10 local is already week 20261026; Sunday 23:59:59 before it is week 20261019.
        long mon = ZonedDateTime.of(2026, 10, 26, 0, 10, 0, 0, CL).toEpochSecond();
        long sun = ZonedDateTime.of(2026, 10, 25, 23, 59, 59, 0, CL).toEpochSecond();
        assertEquals(20261026, TaxMath.weekIdOf(mon, CL));
        assertEquals(20261019, TaxMath.weekIdOf(sun, CL));
        assertEquals(20261026, TaxMath.weekIdOf(ZonedDateTime.of(2026, 10, 28, 15, 0, 0, 0, CL).toEpochSecond(), CL));
    }

    @Test
    void weekIdAcrossBothChileDstChanges() {
        // Chile: DST ends first Saturday of April (24:00), starts first Saturday of September (24:00).
        for (int[] d : new int[][]{{2026, 4, 5}, {2026, 4, 6}, {2026, 9, 6}, {2026, 9, 7}}) {
            ZonedDateTime z = ZonedDateTime.of(d[0], d[1], d[2], 0, 10, 0, 0, CL);
            int expected = z.toLocalDate().getDayOfWeek().getValue() == 1
                    ? d[0] * 10000 + d[1] * 100 + d[2]
                    : TaxMath.idOf(z.toLocalDate().minusDays(z.toLocalDate().getDayOfWeek().getValue() - 1));
            assertEquals(expected, TaxMath.weekIdOf(z.toEpochSecond(), CL));
        }
    }

    @Test
    void previousAndNextWeekCrossMonthsAndYears() {
        assertEquals(20261019, TaxMath.previousWeek(20261026));
        assertEquals(20261102, TaxMath.nextWeek(20261026));
        assertEquals(20261228, TaxMath.previousWeek(20270104));
        assertEquals(20270104, TaxMath.nextWeek(20261228));
    }

    @Test
    void pauseOncePerTwelveWeeksAndCoversExactlyOneClose() {
        long now = 1_800_000_000L;
        assertTrue(TaxMath.pauseAvailable(now, 0));
        assertFalse(TaxMath.pauseAvailable(now, now - TaxMath.PAUSE_COOLDOWN_SECONDS + 1));
        assertTrue(TaxMath.pauseAvailable(now, now - TaxMath.PAUSE_COOLDOWN_SECONDS));
        long until = TaxMath.pauseUntil(now, 0);
        assertEquals(now + TaxMath.WEEK_SECONDS, until);
        // the close 6 days later is skipped, the one 13 days later is not
        assertTrue(TaxMath.inHoliday(now + 6 * 86400L, until));
        assertFalse(TaxMath.inHoliday(now + 13 * 86400L, until));
        // an existing longer holiday is never shortened by a pause
        assertEquals(now + 30 * 86400L, TaxMath.pauseUntil(now, now + 30 * 86400L));
    }

    @Test
    void foundingSeasonIsTwoWeeksByDefault() {
        long created = 1_800_000_000L;
        assertEquals(created + 14 * 86400L, TaxMath.founderHolidayEnd(created, DEFAULTS.num("founderTaxFreeWeeks")));
        assertEquals(created, TaxMath.founderHolidayEnd(created, 0));
    }

    @Test
    void projectedAndNeverNegative() {
        ClanSettings weird = new ClanSettings(Map.of("taxPerMember", "-5", "taxBase", "-1"));
        assertEquals(0L, TaxMath.amountDue(weird, 1, 10, 10));
    }
}
