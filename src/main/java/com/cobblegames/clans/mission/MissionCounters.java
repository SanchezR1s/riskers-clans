package com.cobblegames.clans.mission;

import com.cobblegames.clans.model.MissionType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * The hot-path store of the mission module: bounded ConcurrentHashMap of LongAdder (aggregate events without a dedup key) and a bounded queue of
 * events that carry a dedup key (those are deduplicated in SQL one by one, so they cannot be summed here). The event path only calls
 * {@link #add} / {@link #offerDedup}: O(1), no locks, no IO. The flusher drains both on the DB thread.
 * <p>Also keeps "pending" numbers (points counted locally but not yet visible in the DB snapshot) for the menus.
 */
public final class MissionCounters {
    static final int MAX_KEYS = 40_000;
    static final int MAX_DEDUP = 50_000;
    private static final int MAX_PENDING_CLANS = 5_000;
    private static final int TYPES = MissionType.values().length;

    public record Key(UUID player, int weekId, MissionType type) {}

    /** One drained aggregate: points of one player for one type and week since the last drain. */
    public record Agg(UUID player, long clanId, int weekId, MissionType type, long points) {}

    /** One event with a dedup key. */
    public record DedupEvent(UUID player, long clanId, int weekId, MissionType type, long points, long key, String source) {}

    private static final class Cell {
        final LongAdder adder = new LongAdder();
        volatile long clanId;
        volatile int idle;
        /** Set by the evictor BEFORE the cell leaves the map; a writer that sees it re-routes its points to a fresh cell. */
        volatile boolean dead;
    }

    private final ConcurrentHashMap<Key, Cell> cells = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<DedupEvent> dedupQueue = new ConcurrentLinkedDeque<>();
    private final AtomicInteger dedupSize = new AtomicInteger();
    private final ConcurrentHashMap<Long, LongAdder[]> pendingByClan = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, LongAdder> pendingByPlayer = new ConcurrentHashMap<>();
    private final LongAdder dropped = new LongAdder();

    // ------------------------------------------------------------------ hot path

    /** @return false when the table is full (the event is dropped and counted). */
    public boolean add(UUID player, long clanId, int weekId, MissionType type, long points) {
        Key k = new Key(player, weekId, type);
        if (!addToCell(k, clanId, points)) { dropped.increment(); return false; }
        pend(clanId, player, type, points);
        return true;
    }

    private boolean addToCell(Key k, long clanId, long points) {
        for (int attempt = 0; attempt < 16; attempt++) {
            Cell c = cells.get(k);
            boolean added = false;
            if (c == null) {
                if (cells.size() >= MAX_KEYS) return false;
                // The points go in BEFORE the cell is published: a drain that sees the cell always finds them, so a fresh cell can never reach
                // 3 empty drains (and be evicted) in the window between its creation and our add. The old order (publish, then add) let a
                // tight drain loop evict the cell 16 times in a row and the points were dropped (flaky 199,999 / 200,000).
                Cell fresh = new Cell();
                fresh.clanId = clanId;
                fresh.adder.add(points);
                Cell prev = cells.putIfAbsent(k, fresh);
                if (prev == null) {
                    if (!fresh.dead) return true;
                    c = fresh;                    // evicted already (cannot normally happen): take the points back below
                    added = true;
                } else {
                    c = prev;                     // somebody else created it first; ours was never visible, discard it
                }
            }
            if (!added) {
                c.clanId = clanId;
                c.idle = 0;
                c.adder.add(points);
                if (!c.dead) return true;
            }
            // The evictor removed this cell concurrently: take back whatever is still in it (exactly one of us gets each increment) and retry.
            cells.remove(k, c);                    // the evictor may not have removed it yet: never retry on the same dead cell
            points = c.adder.sumThenReset();
            if (points == 0L) return true;
        }
        return false;
    }

    /** @return false when the queue is full (dropped and counted). */
    public boolean offerDedup(DedupEvent e) {
        if (dedupSize.incrementAndGet() > MAX_DEDUP) {
            dedupSize.decrementAndGet();
            dropped.increment();
            return false;
        }
        dedupQueue.offerLast(e);
        pend(e.clanId(), e.player(), e.type(), e.points());
        return true;
    }

    private void pend(long clanId, UUID player, MissionType type, long points) {
        LongAdder[] arr = pendingByClan.get(clanId);
        if (arr == null && pendingByClan.size() < MAX_PENDING_CLANS) {
            arr = pendingByClan.computeIfAbsent(clanId, id -> newAdders());
        }
        if (arr != null) arr[type.ordinal()].add(points);
        LongAdder p = pendingByPlayer.get(player);
        if (p == null && pendingByPlayer.size() < MAX_KEYS) p = pendingByPlayer.computeIfAbsent(player, u -> new LongAdder());
        if (p != null) p.add(points);
    }

    private static LongAdder[] newAdders() {
        LongAdder[] a = new LongAdder[TYPES];
        for (int i = 0; i < TYPES; i++) a[i] = new LongAdder();
        return a;
    }

    // ------------------------------------------------------------------ menus

    public long pendingClan(long clanId, MissionType type) {
        LongAdder[] a = pendingByClan.get(clanId);
        if (a == null) return 0L;
        if (type == MissionType.GRAN_META) {
            long s = 0;
            for (LongAdder x : a) s += x.sum();
            return Math.max(0L, s);
        }
        return Math.max(0L, a[type.ordinal()].sum());
    }

    public long pendingPlayer(UUID player) {
        LongAdder a = pendingByPlayer.get(player);
        return a == null ? 0L : Math.max(0L, a.sum());
    }

    public long dropped() { return dropped.sum(); }

    // ------------------------------------------------------------------ DB thread

    /** Moves every non-zero counter into the returned list. Idle zero entries are evicted after 3 consecutive empty drains. */
    public List<Agg> drainAggregates() {
        List<Agg> out = new ArrayList<>();
        for (Iterator<Map.Entry<Key, Cell>> it = cells.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Key, Cell> e = it.next();
            Cell c = e.getValue();
            long v = c.adder.sumThenReset();
            if (v > 0) {
                out.add(new Agg(e.getKey().player(), c.clanId, e.getKey().weekId(), e.getKey().type(), v));
            } else if (++c.idle >= 3) {
                c.dead = true;
                cells.remove(e.getKey(), c);
                long late = c.adder.sumThenReset();   // a writer that raced the eviction
                if (late > 0) out.add(new Agg(e.getKey().player(), c.clanId, e.getKey().weekId(), e.getKey().type(), late));
            }
        }
        return out;
    }

    public List<DedupEvent> drainDedup(int max) {
        List<DedupEvent> out = new ArrayList<>();
        DedupEvent e;
        while (out.size() < max && (e = dedupQueue.pollFirst()) != null) {
            dedupSize.decrementAndGet();
            out.add(e);
        }
        return out;
    }

    /** Called some seconds after a batch committed, when the DB snapshot already includes the points. */
    public void releasePending(long clanId, UUID player, MissionType type, long points) {
        LongAdder[] a = pendingByClan.get(clanId);
        if (a != null) a[type.ordinal()].add(-points);
        LongAdder p = pendingByPlayer.get(player);
        if (p != null) p.add(-points);
    }

    /** Removes pending entries that went back to zero. */
    public void sweepPending() {
        pendingByPlayer.values().removeIf(a -> a.sum() <= 0);
        pendingByClan.values().removeIf(arr -> {
            for (LongAdder x : arr) if (x.sum() > 0) return false;
            return true;
        });
    }

    public int cellCount() { return cells.size(); }

    public int dedupBacklog() { return dedupSize.get(); }
}
