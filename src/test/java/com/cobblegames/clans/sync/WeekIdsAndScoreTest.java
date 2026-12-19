package com.cobblegames.clans.sync;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.MemberWeekRow;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WeekIdsAndScoreTest {
    private static final ZoneId CL = ZoneId.of("America/Santiago");

    private static long epoch(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, CL).toEpochSecond();
    }

    @Test
    void weekIsTheMondayInChileTime() {
        // Sunday 23:30 Chile is already Monday in UTC: the week must still be the one that started 2026-10-19
        assertEquals(20261019, WeekIds.current(epoch(2026, 10, 25, 23, 30), CL));
        assertEquals(20261026, WeekIds.current(epoch(2026, 10, 26, 0, 5), CL));
        assertEquals(20261019, WeekIds.current(epoch(2026, 10, 19, 0, 0), CL));
    }

    @Test
    void weekIdsAcrossDstAndYearBoundaries() {
        // Chile DST starts Sunday 2026-09-06 (clocks forward at 24:00 Saturday); the Monday after is 2026-09-07
        assertEquals(20260907, WeekIds.current(epoch(2026, 9, 7, 0, 10), CL));
        assertEquals(20260831, WeekIds.current(epoch(2026, 9, 6, 12, 0), CL));
        assertEquals(20251229, WeekIds.previous(20260105));
        assertEquals(20261019, WeekIds.previous(20261026));
    }

    @Test
    void liveScoreCountsOnlyMembersWhoMetThePersonalGoal() {
        ClanSettings s = ClanSettings.defaults();   // goal 200 PtC, at least 2 types with 40+ each
        List<MemberWeekRow> rows = List.of(
                TestRows.weekMember(1, 20261019, TestRows.uuid(1), 300, "{\"CAPTURADORES\":150,\"ENTRENADORES\":150}"),
                TestRows.weekMember(1, 20261019, TestRows.uuid(2), 700, "{\"CAPTURADORES\":700}"),
                TestRows.weekMember(1, 20261019, TestRows.uuid(3), 100, "{\"CAPTURADORES\":60,\"ENTRENADORES\":40}"));
        assertEquals(300 / Math.sqrt(1 / 10.0), LiveScore.score(rows, s), 1e-9);
    }

    @Test
    void liveScoreCapsEachPersonAtSixHundredAndNormalisesBySqrtOfQualified() {
        ClanSettings s = ClanSettings.defaults();
        String two = "{\"CAPTURADORES\":450,\"ENTRENADORES\":450}";
        List<MemberWeekRow> rows = List.of(
                TestRows.weekMember(1, 1, TestRows.uuid(1), 900, two),
                TestRows.weekMember(1, 1, TestRows.uuid(2), 500, two));
        assertEquals((600 + 500) / Math.sqrt(2 / 10.0), LiveScore.score(rows, s), 1e-9);
        assertEquals(0.0, LiveScore.score(List.of(), s), 0.0);
    }

    @Test
    void malformedPointsByTypeNeverThrows() {
        ClanSettings s = ClanSettings.defaults();
        List<MemberWeekRow> rows = List.of(TestRows.weekMember(1, 1, TestRows.uuid(1), 999, "not json"),
                TestRows.weekMember(1, 1, TestRows.uuid(2), 999, ""));
        assertEquals(0.0, LiveScore.score(rows, s), 0.0);
    }
}
