package com.cobblegames.clans.week;

import com.cobblegames.clans.model.Division;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RankingMathTest {
    private static RankingMath.Entry e(long id, int level, double score, long reached, int wins) {
        return new RankingMath.Entry(id, level, score, reached, wins);
    }

    @Test
    void scoreCapsEachMemberAndNormalisesBySize() {
        assertEquals(0.0, RankingMath.score(List.of()), 1e-9);
        // 10 qualified members with 100 each: sum 1000, factor 1/sqrt(1) = 1
        List<Long> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) ten.add(100L);
        assertEquals(1000.0, RankingMath.score(ten), 1e-9);
        // a member above 600 counts as 600
        assertEquals(600.0 / Math.sqrt(0.1), RankingMath.score(List.of(5000L)), 1e-9);
        // 30 members: factor 1/sqrt(3)
        List<Long> thirty = new ArrayList<>();
        for (int i = 0; i < 30; i++) thirty.add(200L);
        assertEquals(6000.0 / Math.sqrt(3.0), RankingMath.score(thirty), 1e-6);
    }

    @Test
    void divisionByLevelAndForcedPromotion() {
        assertEquals(Division.BRONZE, RankingMath.baseDivision(1));
        assertEquals(Division.BRONZE, RankingMath.baseDivision(2));
        assertEquals(Division.SILVER, RankingMath.baseDivision(3));
        assertEquals(Division.SILVER, RankingMath.baseDivision(4));
        assertEquals(Division.GOLD, RankingMath.baseDivision(5));
        assertEquals(Division.BRONZE, RankingMath.effectiveDivision(2, 1));
        assertEquals(Division.SILVER, RankingMath.effectiveDivision(2, 2));
        assertEquals(Division.GOLD, RankingMath.effectiveDivision(4, 5));
        assertEquals(Division.GOLD, RankingMath.effectiveDivision(5, 9));
        assertTrue(RankingMath.promoted(1, 2));
        assertFalse(RankingMath.promoted(5, 2));
    }

    @Test
    void smallDivisionsMergeIntoTheSuperiorOne() {
        List<RankingMath.Entry> in = new ArrayList<>();
        for (int i = 1; i <= 2; i++) in.add(e(i, 1, 100 + i, 0, 0));        // 2 bronze  -> merge into silver
        for (int i = 3; i <= 4; i++) in.add(e(i, 3, 100 + i, 0, 0));        // 2 silver  -> 4 together, stays silver
        Map<Division, List<RankingMath.Entry>> r = RankingMath.rank(in);
        assertFalse(r.containsKey(Division.BRONZE));
        assertEquals(4, r.get(Division.SILVER).size());
        assertFalse(r.containsKey(Division.GOLD));
        assertEquals(4L, r.get(Division.SILVER).get(0).clanId());          // highest score first
    }

    @Test
    void chainedMergeReachesGoldAndGoldStaysAsIs() {
        List<RankingMath.Entry> in = List.of(e(1, 1, 5, 0, 0), e(2, 3, 6, 0, 0), e(3, 5, 7, 0, 0));
        Map<Division, List<RankingMath.Entry>> r = RankingMath.rank(in);
        assertEquals(1, r.size());
        assertEquals(3, r.get(Division.GOLD).size());
    }

    @Test
    void fourOrMoreClansKeepTheirDivision() {
        List<RankingMath.Entry> in = new ArrayList<>();
        for (int i = 1; i <= 4; i++) in.add(e(i, 1, 10 * i, 0, 0));
        for (int i = 5; i <= 8; i++) in.add(e(i, 3, 10 * i, 0, 0));
        Map<Division, List<RankingMath.Entry>> r = RankingMath.rank(in);
        assertEquals(4, r.get(Division.BRONZE).size());
        assertEquals(4, r.get(Division.SILVER).size());
    }

    @Test
    void tiesGoToTheEarlierThenToTheLowerId() {
        List<RankingMath.Entry> in = List.of(e(9, 1, 50, 300, 0), e(7, 1, 50, 100, 0), e(8, 1, 50, 0, 0), e(6, 1, 50, 100, 0));
        List<RankingMath.Entry> bronze = RankingMath.rank(in).get(Division.BRONZE);
        // merged up (4 clans stay bronze). order: reached 100 (id 6 then 7), reached 300 (id 9), unknown reached (id 8) last
        assertEquals(List.of(6L, 7L, 9L, 8L), bronze.stream().map(RankingMath.Entry::clanId).toList());
    }

    @Test
    void forcedPromotionMovesTheClanUp() {
        List<RankingMath.Entry> in = new ArrayList<>();
        for (int i = 1; i <= 4; i++) in.add(e(i, 3, 10 * i, 0, 0));
        in.add(e(10, 2, 999, 0, 2));                                         // level 2 but two wins: competes in silver
        Map<Division, List<RankingMath.Entry>> r = RankingMath.rank(in);
        assertEquals(5, r.get(Division.SILVER).size());
        assertEquals(10L, r.get(Division.SILVER).get(0).clanId());
    }

    @Test
    void rivalsArePairedByNeighbourScoreInsideTheDivision() {
        List<RankingMath.Entry> in = new ArrayList<>();
        for (int i = 1; i <= 5; i++) in.add(e(i, 1, i * 10, 0, 0));          // bronze: 5 > 4 > 3 > 2 > 1
        Map<Long, Long> pairs = RankingMath.pairRivals(RankingMath.rank(in));
        assertEquals(4L, pairs.get(5L));
        assertEquals(5L, pairs.get(4L));
        assertEquals(2L, pairs.get(3L));
        assertEquals(3L, pairs.get(2L));
        assertEquals(2L, pairs.get(1L));                                     // odd one out pairs with the one above it
        assertEquals(5, pairs.size());
    }

    @Test
    void aLoneClanHasNoRival() {
        assertTrue(RankingMath.pairRivals(RankingMath.rank(List.of(e(1, 1, 5, 0, 0)))).isEmpty());
    }
}
