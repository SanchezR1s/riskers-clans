package com.cobblegames.clans.sync;

import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.EventKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventPlannerTest {
    private static ClanEvent ev(long seq, long clan, EventKind k, long version) {
        return new ClanEvent(seq, clan, k, version, 1000L + seq);
    }

    private static java.util.function.LongUnaryOperator cache(Map<Long, Long> m) {
        return id -> m.getOrDefault(id, -1L);
    }

    @Test
    void higherVersionReloadsEqualOrLowerIsIgnored() {
        var plan = EventPlanner.plan(List.of(ev(5, 1, EventKind.CLAN, 7), ev(6, 2, EventKind.MEMBERS, 3)), 4, Set.of(),
                cache(Map.of(1L, 6L, 2L, 3L)));
        assertEquals(Set.of(1L), plan.fullRefresh());
        assertTrue(plan.progressRefresh().isEmpty());
        assertEquals(6, plan.newLastSeq());
    }

    @Test
    void unknownClanAlwaysLoads() {
        var plan = EventPlanner.plan(List.of(ev(1, 9, EventKind.TAG, 1)), 0, Set.of(), cache(Map.of()));
        assertEquals(Set.of(9L), plan.fullRefresh());
    }

    @Test
    void progressAndMissionsOnlyReloadWeekData() {
        var plan = EventPlanner.plan(List.of(ev(1, 1, EventKind.PROGRESS, 4), ev(2, 2, EventKind.MISSIONS, 4)), 0, Set.of(),
                cache(Map.of(1L, 4L, 2L, 4L)));
        assertTrue(plan.fullRefresh().isEmpty());
        assertEquals(Set.of(1L, 2L), plan.progressRefresh());
    }

    @Test
    void progressForUncachedClanBecomesFullAndFullWinsOverProgress() {
        var plan = EventPlanner.plan(List.of(ev(1, 1, EventKind.PROGRESS, 4), ev(2, 1, EventKind.CLAN, 9), ev(3, 5, EventKind.PROGRESS, 1)),
                0, Set.of(), cache(Map.of(1L, 4L)));
        assertEquals(Set.of(1L, 5L), plan.fullRefresh());
        assertTrue(plan.progressRefresh().isEmpty());
    }

    @Test
    void rereadWindowDoesNotReapplyButLateLowerSeqIsApplied() {
        // last applied seq is 10 and the previous poll returned 8, 9, 10. This poll re-reads them and also finds seq 7,
        // a transaction that took a low seq but committed late.
        var events = List.of(ev(7, 3, EventKind.CLAN, 5), ev(8, 1, EventKind.PROGRESS, 2), ev(9, 2, EventKind.CLAN, 8), ev(10, 1, EventKind.PROGRESS, 2));
        var plan = EventPlanner.plan(events, 10, Set.of(8L, 9L, 10L), cache(Map.of(1L, 2L, 2L, 1L, 3L, 4L)));
        assertEquals(Set.of(3L), plan.fullRefresh());
        assertTrue(plan.progressRefresh().isEmpty());
        assertEquals(10, plan.newLastSeq());
        assertEquals(Set.of(7L, 8L, 9L, 10L), plan.seen());
    }

    @Test
    void settingsEventsAreFlaggedAndClanZeroIgnoredOtherwise() {
        var plan = EventPlanner.plan(List.of(ev(1, 0, EventKind.SETTINGS, 12), ev(2, 0, EventKind.CLAN, 1)), 0, Set.of(), cache(Map.of()));
        assertTrue(plan.settingsChanged());
        assertTrue(plan.fullRefresh().isEmpty());
        assertFalse(plan.isEmpty());
    }

    @Test
    void emptyPollKeepsLastSeq() {
        var plan = EventPlanner.plan(List.of(), 42, Set.of(), cache(Map.of()));
        assertTrue(plan.isEmpty());
        assertEquals(42, plan.newLastSeq());
    }
}
