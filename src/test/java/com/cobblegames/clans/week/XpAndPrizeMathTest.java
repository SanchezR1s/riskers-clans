package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class XpAndPrizeMathTest {
    private final ClanSettings s = ClanSettings.defaults();

    private static MissionRow m(int slot, MissionType t, long target, long progress) {
        return new MissionRow(1L, 20261019, slot, t, target, progress, 1);
    }

    @Test
    void tallySeparatesOptionalMissions() {
        List<MissionRow> rows = List.of(
                m(0, MissionType.GRAN_META, 100, 100), m(1, MissionType.CAPTURADORES, 50, 50), m(2, MissionType.ENTRENADORES, 50, 10),
                m(3, MissionType.CRIADORES, 50, 50), m(4, MissionType.EXPLORADORES, 50, 50));
        XpMath.MissionTally t = XpMath.tally(rows);
        assertEquals(4, t.done());
        assertEquals(5, t.total());
        assertEquals(3, t.requiredDone());
        assertEquals(4, t.requiredTotal());
        assertFalse(t.allRequiredDone());
        assertTrue(XpMath.streakWeek(t));                       // 3 of 4 required = 75 %
    }

    @Test
    void streakNeedsThreeQuartersOfTheRequiredSet() {
        assertTrue(XpMath.streakWeek(new XpMath.MissionTally(4, 5, 4, 5)));      // 4 of 5
        assertFalse(XpMath.streakWeek(new XpMath.MissionTally(3, 5, 3, 5)));     // 3 of 5 = 60 %
        assertTrue(XpMath.streakWeek(new XpMath.MissionTally(3, 4, 3, 4)));
        assertFalse(XpMath.streakWeek(new XpMath.MissionTally(0, 0, 0, 0)));
    }

    @Test
    void zeroTargetMissionNeverCountsAsDone() {
        assertEquals(0, XpMath.tally(List.of(m(0, MissionType.CAPTURADORES, 0, 0))).done());
    }

    @Test
    void weeklyXpAddsBonusesAndMultipliers() {
        XpMath.MissionTally t = new XpMath.MissionTally(4, 4, 4, 4);
        // 1000 ptc xp + 4 x 150 + 250 all-bonus + 600 first place = 2450
        assertEquals(2450L, XpMath.weeklyXp(s, 1000, t, 1, false, 0));
        // rival win +10 %
        assertEquals(2695L, XpMath.weeklyXp(s, 1000, t, 1, true, 0));
        // streak 2 = +10 %, streak 9 is capped at +20 %
        assertEquals(2695L, XpMath.weeklyXp(s, 1000, t, 1, false, 2));
        assertEquals(2940L, XpMath.weeklyXp(s, 1000, t, 1, false, 9));
        // both: 100 + 10 + 20 = 130 %
        assertEquals(Math.round(2450 * 1.30), XpMath.weeklyXp(s, 1000, t, 1, true, 9));
        // no placement, no all-bonus
        assertEquals(1000L + 2 * 150L, XpMath.weeklyXp(s, 1000, new XpMath.MissionTally(2, 4, 2, 4), 0, false, 0));
    }

    @Test
    void rankPrizeIsScaledByQualifiedShare() {
        // 20 members at the opening, 10 needed for the full prize
        assertEquals(250_000L, S3PrizesStep.rankPrize(s, Division.GOLD, 1, 10, 20));
        assertEquals(125_000L, S3PrizesStep.rankPrize(s, Division.GOLD, 1, 5, 20));
        assertEquals(250_000L, S3PrizesStep.rankPrize(s, Division.GOLD, 1, 20, 20));      // never above 1.0
        assertEquals(110_000L, S3PrizesStep.rankPrize(s, Division.SILVER, 2, 10, 20));
        assertEquals(35_000L, S3PrizesStep.rankPrize(s, Division.BRONZE, 3, 3, 5));
        // odd size: ceil(5/2) = 3 qualified needed
        assertEquals(1.0, S3PrizesStep.multiplier(3, 5), 1e-9);
        assertEquals(2.0 / 3.0, S3PrizesStep.multiplier(2, 5), 1e-9);
        assertEquals(1.0, S3PrizesStep.multiplier(1, 0), 1e-9);
    }

    @Test
    void crownNames() {
        assertEquals("CROWN_GOLD", S3PrizesStep.crown(1));
        assertEquals("CROWN_SILVER", S3PrizesStep.crown(2));
        assertEquals("CROWN_BRONZE", S3PrizesStep.crown(3));
    }

    @Test
    void rivalsFromSettledRowsPairNeighboursPerDivision() {
        List<ClanWeekRow> rows = List.of(
                new ClanWeekRow(1, 1L, Division.BRONZE, 5, 0, 300, 1, 0, "{}"), new ClanWeekRow(1, 2L, Division.BRONZE, 5, 0, 200, 2, 0, "{}"),
                new ClanWeekRow(1, 3L, Division.BRONZE, 5, 0, 100, 3, 0, "{}"), new ClanWeekRow(1, 4L, Division.BRONZE, 5, 0, 50, 4, 0, "{}"),
                new ClanWeekRow(1, 9L, Division.GOLD, 5, 0, 500, 1, 0, "{}"));
        Map<Long, Long> r = S6GenerateStep.pairFromRows(rows);
        assertEquals(2L, r.get(1L));
        assertEquals(1L, r.get(2L));
        assertEquals(4L, r.get(3L));
        assertEquals(3L, r.get(4L));
        assertNull(r.get(9L));
    }
}
