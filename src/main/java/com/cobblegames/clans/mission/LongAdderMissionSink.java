package com.cobblegames.clans.mission;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.week.WeekCalendar;
import com.cobblegames.clans.week.WeekTuning;

import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

/**
 * HOT PATH implementation of {@link MissionEventSink}. Runs on the server thread: map lookups on the immutable snapshot, one array read of the pool,
 * a few integer compares, one LongAdder.add. No IO, no locks, no scheduling, no per-tick work. Everything heavy happens in the flusher on the DB thread.
 *
 * <p>Amounts: for {@link #record} (Cobblemon hooks) {@code amount} is the number of "event weights" and points = amount x pointsPerEvent of the pool
 * (a shiny capture passes 20 so it is worth 40 PtC with the default 2 PtC capture). For {@link #recordExternal} (staff command, Gyms) {@code amount}
 * is the PtC directly, no happy-hour multiplier and no local token bucket (the SQL caps still apply).
 */
public final class LongAdderMissionSink implements MissionEventSink {
    private static final int DEDUP_CACHE = 8192;

    private final SnapshotHolder snapshot;
    private final SettingsHolder settings;
    private final JsonMissionPool pool;
    private final WeekCalendar calendar;
    private final DbClock clock;
    private final MissionCounters counters;
    private final TokenBuckets buckets;

    private volatile TimeWindow win;
    private volatile java.util.function.BooleanSupplier readOnly = () -> false;
    private final LongAdder droppedLocal = new LongAdder();
    /** Direct-mapped "recently seen dedup keys" filter, a cheap first filter only (SQL is authoritative). */
    private final long[] seen = new long[DEDUP_CACHE];
    private ClanSettings cachedSettings;
    private boolean happyEnabled = true;
    private int happyPct = 150;

    public LongAdderMissionSink(SnapshotHolder snapshot, SettingsHolder settings, JsonMissionPool pool, WeekCalendar calendar, DbClock clock,
                                MissionCounters counters, TokenBuckets buckets) {
        this.snapshot = snapshot;
        this.settings = settings;
        this.pool = pool;
        this.calendar = calendar;
        this.clock = clock;
        this.counters = counters;
        this.buckets = buckets;
    }

    @Override
    public void record(UUID player, MissionType type, long amount, long dedupKey) {
        accept(player, type, amount, dedupKey, false, "");
    }

    @Override
    public void recordExternal(UUID player, MissionType type, long amount, long dedupKey, String source) {
        accept(player, type, amount, dedupKey, true, source == null ? "" : source);
    }

    /** config readOnly kill-switch: events are dropped while it is on. */
    public void readOnly(java.util.function.BooleanSupplier s) { this.readOnly = s == null ? () -> false : s; }

    /** PvP win: the rival must be in ANOTHER clan, and the same pair counts at most 2 per day and 3 per week. */
    public void recordPvp(UUID winner, UUID loser, long dedupKey) {
        if (winner == null || loser == null || winner.equals(loser)) return;
        ClanSnapshot snap = snapshot.get();
        PlayerClanView w = snap.players().get(winner);
        PlayerClanView l = snap.players().get(loser);
        if (w == null || l == null || w.clanId() == l.clanId()) { droppedLocal.increment(); return; }
        long now = clock.nowSeconds();
        TimeWindow tw = window(now);
        JsonMissionPool.Def duel = pool.raw(MissionType.DUELISTAS);
        int perDay = duel == null ? 2 : duel.pairPerDay(), perWeek = duel == null ? 3 : duel.pairPerWeek();
        if (!buckets.tryPair(winner, loser, tw.weekId, tw.dayIdx(now), perDay, perWeek)) { droppedLocal.increment(); return; }
        accept(winner, MissionType.DUELISTAS, 1, dedupKey, false, "");
    }

    /**
     * Gyms hook: the challenger earns the "reto" PtC and the leader the "defensa" PtC, each once per distinct (challenger, leader) pair and week
     * (dedup in SQL). Same-clan pairs are ignored (collusion).
     */
    public void recordGym(UUID challenger, UUID leader) {
        JsonMissionPool.Def d = pool.raw(MissionType.LIDERES);
        recordGym(challenger, leader, d == null ? MissionApi.GYM_CHALLENGE_PTC : d.challengePtc(), d == null ? MissionApi.GYM_DEFENSE_PTC : d.defensePtc());
    }

    public void recordGym(UUID challenger, UUID leader, long challengePtc, long defensePtc) {
        if (challenger == null || leader == null || challenger.equals(leader)) return;
        ClanSnapshot snap = snapshot.get();
        PlayerClanView c = snap.players().get(challenger);
        PlayerClanView l = snap.players().get(leader);
        if (c == null || l == null || c.clanId() == l.clanId()) { droppedLocal.increment(); return; }
        accept(challenger, MissionType.LIDERES, challengePtc, DedupKeys.of(challenger, leader, challenger), true, "gyms");
        accept(leader, MissionType.LIDERES, defensePtc, DedupKeys.of(challenger, leader, leader), true, "gyms");
    }

    private boolean accept(UUID player, MissionType type, long amount, long dedupKey, boolean external, String source) {
        if (player == null || type == null || amount <= 0 || type == MissionType.GRAN_META) return false;
        ClanSettings s = settings.get();
        if (s.frozenAll() || readOnly.getAsBoolean()) { droppedLocal.increment(); return false; }
        ClanSnapshot snap = snapshot.get();
        PlayerClanView pv = snap.players().get(player);
        if (pv == null) return false;                                  // not in a clan: the normal case, not even counted as dropped
        ClanView cv = snap.clans().get(pv.clanId());
        if (cv == null || (cv.state() != ClanState.ACTIVE && cv.state() != ClanState.GRACE)) { droppedLocal.increment(); return false; }
        JsonMissionPool.Def d = pool.raw(type);
        if (d == null || !d.launchEnabled()) return false;
        long now = clock.nowSeconds();
        TimeWindow tw = window(now);
        if (!external && !buckets.tryAcquire(player, type, d.perMinuteCap(), d.perHourCap(), now)) { droppedLocal.increment(); return false; }
        long points = external ? amount : amount * d.pointsPerEvent();
        if (!external) {
            refreshSettings(s);
            if (happyEnabled && tw.happyHour(now)) points = points * happyPct / 100L;
        }
        if (points <= 0) return false;
        if (dedupKey != 0L) {
            int slot = (int) (DedupKeys.mix(dedupKey ^ tw.weekId) & (DEDUP_CACHE - 1));
            long tag = dedupKey ^ ((long) tw.weekId << 32) ^ type.ordinal();
            if (seen[slot] == tag) return false;                       // already counted on this node this week
            seen[slot] = tag;
            String kind = (external ? "X_" : "") + type.name();
            return counters.offerDedup(new MissionCounters.DedupEvent(player, pv.clanId(), tw.weekId, type, points, dedupKey, kind));
        }
        return counters.add(player, pv.clanId(), tw.weekId, type, points);
    }

    private TimeWindow window(long now) {
        TimeWindow w = win;
        if (w == null || !w.contains(now) || w.happySrc != com.cobblegames.clans.config.LiveRules.get().happy()) { // identity compare: rebuilt only when the schedule setting changed
            w = TimeWindow.of(calendar, now);
            win = w;
        }
        return w;
    }

    private void refreshSettings(ClanSettings s) {
        if (s == cachedSettings) return;
        happyEnabled = WeekTuning.bool(s, WeekTuning.HAPPY_HOUR_ENABLED, true);
        happyPct = (int) Math.max(100L, Math.min(300L, WeekTuning.num(s, WeekTuning.HAPPY_HOUR_PCT, 150)));
        cachedSettings = s;
    }

    @Override public int shinyWeight() { JsonMissionPool.Def d = pool.raw(MissionType.CAPTURADORES); return d == null ? 20 : d.shinyWeight(); }

    @Override public int legendaryWeight() { JsonMissionPool.Def d = pool.raw(MissionType.CAPTURADORES); return d == null ? 10 : d.legendaryWeight(); }

    /** Current week id as the sink sees it (cheap), for the flusher. */
    int currentWeekId() { return window(clock.nowSeconds()).weekId; }

    @Override public long unflushedClanPoints(long clanId, MissionType type) { return counters.pendingClan(clanId, type); }

    @Override public long unflushedPlayerPoints(UUID player) { return counters.pendingPlayer(player); }

    @Override public long droppedEvents() { return droppedLocal.sum() + counters.dropped(); }
}
