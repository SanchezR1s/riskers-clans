package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.MissionType;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EligibilityTest {
    private static final long H = 3600L;
    private final ClanSettings s = ClanSettings.defaults();

    private static Map<MissionType, Long> pts(Object... kv) {
        Map<MissionType, Long> m = new EnumMap<>(MissionType.class);
        for (int i = 0; i < kv.length; i += 2) m.put((MissionType) kv[i], ((Number) kv[i + 1]).longValue());
        return m;
    }

    private static Eligibility.Inputs in(long play, long inClan, boolean opening, Map<MissionType, Long> p, boolean online) {
        return new Eligibility.Inputs(play, inClan, opening, p, online);
    }

    @Test
    void goalNeedsTotalAndTwoTypes() {
        assertTrue(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 120, MissionType.ENTRENADORES, 80), s));
        // 200 total but all in one type
        assertFalse(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 200), s));
        // two types but one under 40 PtC
        assertFalse(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 190, MissionType.ENTRENADORES, 39), s));
        // two types, 199 total
        assertFalse(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 100, MissionType.ENTRENADORES, 99), s));
        // exactly on the boundary
        assertTrue(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 160, MissionType.ENTRENADORES, 40), s));
        // GRAN_META is not a personal type
        assertFalse(Eligibility.personalGoalMet(pts(MissionType.CAPTURADORES, 160, MissionType.GRAN_META, 100), s));
        assertFalse(Eligibility.personalGoalMet(null, s));
    }

    @Test
    void qualifiedNeedsPlaytimeTenureAndGoal() {
        Map<MissionType, Long> ok = pts(MissionType.CAPTURADORES, 150, MissionType.CRIADORES, 60);
        assertTrue(Eligibility.qualified(in(2 * H, 24 * H, false, ok, true), s));
        assertFalse(Eligibility.qualified(in(2 * H - 1, 24 * H, false, ok, true), s));
        assertFalse(Eligibility.qualified(in(10 * H, 24 * H - 1, false, ok, true), s));
        // present in the opening snapshot: tenure does not matter
        assertTrue(Eligibility.qualified(in(10 * H, 0, true, ok, true), s));
        assertFalse(Eligibility.qualified(in(10 * H, 100 * H, true, pts(MissionType.CAPTURADORES, 10), true), s));
    }

    @Test
    void itemsNeedTenHoursAndOnlineOrRealTime() {
        Map<MissionType, Long> ok = pts(MissionType.CAPTURADORES, 150, MissionType.CRIADORES, 60);
        assertTrue(Eligibility.itemEligible(in(10 * H, 48 * H, true, ok, true), s));
        assertFalse(Eligibility.itemEligible(in(10 * H - 1, 48 * H, true, ok, true), s));
        // cracked account with 10 real hours qualifies
        assertTrue(Eligibility.itemEligible(in(10 * H, 48 * H, true, ok, false), s));
        assertFalse(Eligibility.itemEligible(in(9 * H, 48 * H, true, ok, false), s));
        // not even qualified
        assertFalse(Eligibility.itemEligible(in(50 * H, 48 * H, true, pts(MissionType.CAPTURADORES, 10), true), s));
    }

    @Test
    void missingPtcIsClampedAtZero() {
        assertEquals(120L, Eligibility.missingPtc(pts(MissionType.CAPTURADORES, 80), s));
        assertEquals(0L, Eligibility.missingPtc(pts(MissionType.CAPTURADORES, 500), s));
        assertEquals(200L, Eligibility.missingPtc(null, s));
    }
}
