package com.cobblegames.clans.mission;

import com.cobblegames.clans.model.MissionType;

import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-node, in-memory approximate limiter (design 6.3 "en el oyente"): fixed minute and hour windows per (player, type) and per-rival PvP counters
 * (2 per day, 3 per week). Created lazily, bounded, swept by the flusher on the DB thread (never from a tick). Memory is lost on restart and a
 * node may overshoot; the authoritative caps live in SQL. Callers are the server thread, so plain fields are used on purpose (no locks, no CAS).
 */
public final class TokenBuckets {
    static final int MAX_KEYS = 50_000;

    private record Key(UUID player, MissionType type) {}

    private record Pair(UUID winner, UUID loser) {}

    private static final class Bucket {
        long minute = -1;
        int minuteCount;
        long hour = -1;
        int hourCount;
    }

    private static final class PairCount {
        int day = -1;
        int dayCount;
        int week = -1;
        int weekCount;
    }

    private final ConcurrentHashMap<Key, Bucket> buckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Pair, PairCount> pairs = new ConcurrentHashMap<>();

    /**
     * Consumes one event token. perMinuteCap / perHourCap of 0 mean unlimited. Fails open when the table is full (the SQL caps still apply).
     * @return true when the event may count.
     */
    public boolean tryAcquire(UUID player, MissionType type, int perMinuteCap, int perHourCap, long nowSeconds) {
        if (perMinuteCap <= 0 && perHourCap <= 0) return true;
        Key k = new Key(player, type);
        Bucket b = buckets.get(k);
        if (b == null) {
            if (buckets.size() >= MAX_KEYS) return true;
            b = new Bucket();
            Bucket prev = buckets.putIfAbsent(k, b);
            if (prev != null) b = prev;
        }
        long m = nowSeconds / 60L;
        long h = nowSeconds / 3600L;
        if (b.minute != m) { b.minute = m; b.minuteCount = 0; }
        if (b.hour != h) { b.hour = h; b.hourCount = 0; }
        if (perMinuteCap > 0 && b.minuteCount >= perMinuteCap) return false;
        if (perHourCap > 0 && b.hourCount >= perHourCap) return false;
        b.minuteCount++;
        b.hourCount++;
        return true;
    }

    /** PvP: at most perDay wins per day and perWeek per week of the SAME winner over the SAME loser. */
    public boolean tryPair(UUID winner, UUID loser, int weekId, int dayIdx, int perDay, int perWeek) {
        // Unordered: A beating B and B beating A (win-trading) share ONE cap.
        Pair k = winner.compareTo(loser) <= 0 ? new Pair(winner, loser) : new Pair(loser, winner);
        PairCount c = pairs.get(k);
        if (c == null) {
            if (pairs.size() >= MAX_KEYS) return false;   // fail closed: a full table must not become a farming window
            c = new PairCount();
            PairCount prev = pairs.putIfAbsent(k, c);
            if (prev != null) c = prev;
        }
        if (c.week != weekId) { c.week = weekId; c.weekCount = 0; c.day = -1; c.dayCount = 0; }
        if (c.day != dayIdx) { c.day = dayIdx; c.dayCount = 0; }
        if (perDay > 0 && c.dayCount >= perDay) return false;
        if (perWeek > 0 && c.weekCount >= perWeek) return false;
        c.dayCount++;
        c.weekCount++;
        return true;
    }

    /** DB thread, every flush: drops windows that can no longer matter (older than the previous hour / a previous week). */
    public void sweep(long nowSeconds, int currentWeekId) {
        long h = nowSeconds / 3600L;
        for (Iterator<Bucket> it = buckets.values().iterator(); it.hasNext();) {
            if (it.next().hour < h - 1) it.remove();
        }
        for (Iterator<PairCount> it = pairs.values().iterator(); it.hasNext();) {
            if (it.next().week != currentWeekId) it.remove();
        }
    }

    public int size() { return buckets.size() + pairs.size(); }
}
