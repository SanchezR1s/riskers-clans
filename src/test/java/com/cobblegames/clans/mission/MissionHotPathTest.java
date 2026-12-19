package com.cobblegames.clans.mission;

import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.week.WeekCalendar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class MissionHotPathTest {
    private static final ZoneId CL = ZoneId.of("America/Santiago");
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private final UUID loner = UUID.randomUUID();

    private SnapshotHolder snapshot;
    private DbClock clock;
    private MissionCounters counters;
    private TokenBuckets buckets;
    private LongAdderMissionSink sink;

    private static ClanView clan(long id, ClanState state, List<UUID> members) {
        return new ClanView(id, "Clan" + id, TagRender.EMPTY, state, 1, 0L, 10, members.size(), 0L, 0L, members.get(0), "x", Recruiting.OPEN, "",
                0, Division.BRONZE, 0, 0L, List.of(), members, 1L);
    }

    private static long at(int y, int mo, int d, int h, int mi) {
        return LocalDateTime.of(y, mo, d, h, mi, 0).atZone(CL).toEpochSecond();
    }

    private void setNow(long epochSeconds) { clock.setOffsetForTest(epochSeconds * 1000L - System.currentTimeMillis()); }

    @BeforeEach
    void setUp() {
        Map<UUID, PlayerClanView> players = new HashMap<>();
        players.put(alice, new PlayerClanView(alice, 1L, ClanRole.LEADER, TagRender.EMPTY, 1L));
        players.put(bob, new PlayerClanView(bob, 2L, ClanRole.MEMBER, TagRender.EMPTY, 1L));
        players.put(carol, new PlayerClanView(carol, 3L, ClanRole.MEMBER, TagRender.EMPTY, 1L));
        Map<Long, ClanView> clans = new HashMap<>();
        clans.put(1L, clan(1L, ClanState.ACTIVE, List.of(alice)));
        clans.put(2L, clan(2L, ClanState.GRACE, List.of(bob)));
        clans.put(3L, clan(3L, ClanState.FROZEN, List.of(carol)));
        snapshot = new SnapshotHolder();
        snapshot.publish(new ClanSnapshot(players, clans, Map.of(), List.of(), 1L, 0L, false));
        clock = new DbClock();
        setNow(at(2026, 10, 21, 12, 0));                                    // Wednesday noon, no happy hour
        counters = new MissionCounters();
        buckets = new TokenBuckets();
        sink = new LongAdderMissionSink(snapshot, new SettingsHolder(), JsonMissionPool.of(JsonMissionPool.defaults()),
                new WeekCalendar(CL), clock, counters, buckets);
    }

    private long drainedPoints(UUID p, MissionType t) {
        return counters.drainAggregates().stream().filter(a -> a.player().equals(p) && a.type() == t).mapToLong(MissionCounters.Agg::points).sum();
    }

    @Test
    void captureCountsPointsPerEventForActiveAndGraceClans() {
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        sink.record(bob, MissionType.CAPTURADORES, 1, 0L);
        List<MissionCounters.Agg> aggs = counters.drainAggregates();
        Map<UUID, Long> byPlayer = aggs.stream().collect(Collectors.toMap(MissionCounters.Agg::player, MissionCounters.Agg::points));
        assertEquals(4L, byPlayer.get(alice));                               // 2 events x 2 PtC
        assertEquals(2L, byPlayer.get(bob));
        assertEquals(1L, aggs.stream().filter(a -> a.player().equals(alice)).findFirst().get().clanId());
        assertEquals(20261019, aggs.get(0).weekId());
    }

    @Test
    void shiftedWeightsMakeShinyWorthForty() {
        sink.record(alice, MissionType.CAPTURADORES, CobblemonMissionHooks.SHINY_WEIGHT, 0L);
        assertEquals(40L, drainedPoints(alice, MissionType.CAPTURADORES));
    }

    @Test
    void playersWithoutAClanFrozenClansAndGranMetaAreIgnored() {
        sink.record(loner, MissionType.CAPTURADORES, 1, 0L);
        sink.record(carol, MissionType.CAPTURADORES, 1, 0L);                 // FROZEN clan
        sink.record(alice, MissionType.GRAN_META, 5, 0L);
        sink.record(alice, MissionType.INCURSIONES, 1, 0L);                  // not launched
        sink.record(alice, MissionType.CAPTURADORES, 0, 0L);
        assertTrue(counters.drainAggregates().isEmpty());
        assertTrue(sink.droppedEvents() >= 1);
    }

    @Test
    void frozenAllSettingStopsCounting() {
        SettingsHolder settings = new SettingsHolder();
        settings.publish(new com.cobblegames.clans.config.ClanSettings(Map.of("frozen_all", "true")));
        LongAdderMissionSink s = new LongAdderMissionSink(snapshot, settings, JsonMissionPool.of(JsonMissionPool.defaults()),
                new WeekCalendar(CL), clock, counters, buckets);
        s.record(alice, MissionType.CAPTURADORES, 1, 0L);
        assertTrue(counters.drainAggregates().isEmpty());
    }

    @Test
    void perMinuteCapLimitsCapturesLocally() {
        for (int i = 0; i < 40; i++) sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        assertEquals(12 * 2L, drainedPoints(alice, MissionType.CAPTURADORES));   // 12 per minute x 2 PtC
        setNow(at(2026, 10, 21, 12, 1));
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        assertEquals(2L, drainedPoints(alice, MissionType.CAPTURADORES));        // a new minute opens again
    }

    @Test
    void happyHourMultipliesInternalEventsButNotExternalOnes() {
        setNow(at(2026, 10, 24, 18, 30));                                    // Saturday inside the window
        sink.record(alice, MissionType.ENTRENADORES, 1, 0L);                 // 3 PtC x 1.5 = 4 (integer math)
        sink.recordExternal(alice, MissionType.MAZMORRAS, 20, 0L, "test");
        List<MissionCounters.Agg> aggs = counters.drainAggregates();
        assertEquals(4L, aggs.stream().filter(a -> a.type() == MissionType.ENTRENADORES).findFirst().get().points());
        assertEquals(20L, aggs.stream().filter(a -> a.type() == MissionType.MAZMORRAS).findFirst().get().points());
    }

    @Test
    void dedupKeyedEventsGoToTheDedupQueueAndRepeatsAreFilteredLocally() {
        long key = DedupKeys.of(UUID.randomUUID());
        sink.record(alice, MissionType.CRIADORES, 1, key);
        sink.record(alice, MissionType.CRIADORES, 1, key);                   // same egg twice
        sink.record(alice, MissionType.CRIADORES, 1, DedupKeys.of(UUID.randomUUID()));
        assertTrue(counters.drainAggregates().isEmpty());
        List<MissionCounters.DedupEvent> ev = counters.drainDedup(100);
        assertEquals(2, ev.size());
        assertEquals(6L, ev.get(0).points());
        assertEquals("CRIADORES", ev.get(0).source());
    }

    @Test
    void pvpNeedsAnotherClanAndIsLimitedPerPair() {
        UUID dave = UUID.randomUUID();
        // alice vs alice's own clan mate does not exist here; alice vs bob (clans 1 and 2)
        for (int i = 0; i < 5; i++) sink.recordPvp(alice, bob, DedupKeys.of(alice, bob, UUID.randomUUID()));
        assertEquals(2, counters.drainDedup(100).size());                    // 2 per day for the same pair
        sink.recordPvp(alice, dave, 1234L);                                 // unknown player
        sink.recordPvp(alice, loner, 1235L);                                // no clan
        assertTrue(counters.drainDedup(100).isEmpty());
    }

    @Test
    void pvpPerWeekLimitIsThree() {
        for (int day = 0; day < 4; day++) {
            setNow(at(2026, 10, 19 + day, 12, 0));
            for (int i = 0; i < 2; i++) sink.recordPvp(alice, bob, DedupKeys.of(alice, bob, UUID.randomUUID()));
        }
        assertEquals(3, counters.drainDedup(100).size());
    }

    @Test
    void gymHookRewardsBothSidesOncePerPairAndIgnoresSameClan() {
        sink.recordGym(alice, bob, 25, 10);
        sink.recordGym(alice, bob, 25, 10);                                  // same pair again, filtered
        List<MissionCounters.DedupEvent> ev = counters.drainDedup(100);
        assertEquals(2, ev.size());
        assertEquals(25L, ev.stream().filter(e -> e.player().equals(alice)).findFirst().get().points());
        assertEquals(10L, ev.stream().filter(e -> e.player().equals(bob)).findFirst().get().points());
        assertTrue(ev.get(0).source().startsWith("X_"));
        sink.recordGym(alice, alice, 25, 10);
        assertTrue(counters.drainDedup(100).isEmpty());
    }

    @Test
    void pendingNumbersTrackUnflushedPointsUntilReleased() {
        sink.record(alice, MissionType.CAPTURADORES, 3, 0L);
        assertEquals(6L, sink.unflushedClanPoints(1L, MissionType.CAPTURADORES));
        assertEquals(6L, sink.unflushedClanPoints(1L, MissionType.GRAN_META));
        assertEquals(6L, sink.unflushedPlayerPoints(alice));
        MissionCounters.Agg a = counters.drainAggregates().get(0);
        counters.releasePending(a.clanId(), a.player(), a.type(), a.points());
        assertEquals(0L, sink.unflushedClanPoints(1L, MissionType.CAPTURADORES));
        assertEquals(0L, sink.unflushedPlayerPoints(alice));
    }

    @Test
    void emptyEntriesAreEvictedAfterIdleDrains() {
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        counters.drainAggregates();
        assertEquals(1, counters.cellCount());
        counters.drainAggregates();
        counters.drainAggregates();
        counters.drainAggregates();
        assertEquals(0, counters.cellCount());
    }

    @Test
    void tokenBucketsWindowsAreIndependentPerTypeAndPlayer() {
        TokenBuckets b = new TokenBuckets();
        for (int i = 0; i < 3; i++) assertTrue(b.tryAcquire(alice, MissionType.CAPTURADORES, 3, 0, 1000));
        assertFalse(b.tryAcquire(alice, MissionType.CAPTURADORES, 3, 0, 1001));
        assertTrue(b.tryAcquire(bob, MissionType.CAPTURADORES, 3, 0, 1001));
        assertTrue(b.tryAcquire(alice, MissionType.ENTRENADORES, 3, 0, 1001));
        assertTrue(b.tryAcquire(alice, MissionType.CAPTURADORES, 3, 0, 1060));          // next minute
        // unlimited
        for (int i = 0; i < 1000; i++) assertTrue(b.tryAcquire(alice, MissionType.SALVAJES, 0, 0, 5));
        // hourly cap
        for (int i = 0; i < 5; i++) assertTrue(b.tryAcquire(carol, MissionType.CRIADORES, 0, 5, 7200 + i * 70));
        assertFalse(b.tryAcquire(carol, MissionType.CRIADORES, 0, 5, 7200 + 400));
        assertTrue(b.tryAcquire(carol, MissionType.CRIADORES, 0, 5, 10800));
    }

    @Test
    void dedupKeysAreOrderSensitiveNonZeroAndStable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertNotEquals(DedupKeys.of(a, b), DedupKeys.of(b, a));
        assertEquals(DedupKeys.of(a, b), DedupKeys.of(a, b));
        assertNotEquals(0L, DedupKeys.of(a));
        assertEquals(16, DedupKeys.hash16(42L).length);
        assertArrayEquals(DedupKeys.hash16(42L), DedupKeys.hash16(42L));
        assertFalse(java.util.Arrays.equals(DedupKeys.hash16(1L), DedupKeys.hash16(2L)));
    }

    @Test
    void poolValidationRejectsBadFiles() {
        JsonMissionPool.FileModel m = JsonMissionPool.defaults();
        m.missions.put("NOPE", new JsonMissionPool.Entry());
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(m));
        JsonMissionPool.FileModel neg = JsonMissionPool.defaults();
        neg.missions.get("CAPTURADORES").perHourCap = -1;
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(neg));
        JsonMissionPool.FileModel zero = JsonMissionPool.defaults();
        zero.missions.get("CAPTURADORES").pointsPerEvent = 0;
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(zero));
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(new JsonMissionPool.FileModel()));
        JsonMissionPool ok = JsonMissionPool.of(JsonMissionPool.defaults());
        assertTrue(ok.def(MissionType.CAPTURADORES).isPresent());
        assertFalse(ok.enabled().stream().anyMatch(d -> d.type() == MissionType.INCURSIONES));
    }
}
