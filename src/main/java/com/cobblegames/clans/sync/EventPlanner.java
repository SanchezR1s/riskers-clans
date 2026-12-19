package com.cobblegames.clans.sync;

import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.EventKind;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongUnaryOperator;

/**
 * Turns one poll's worth of clan_events rows into "what to reload" (design 3.3). Pure.
 * <p>Gap tolerance: the poll re-reads the last N seconds of events, so a transaction that took a LOWER seq than one already seen but
 * committed later still shows up. An event is NEW when its seq is above the last applied seq OR it was not in the previous poll's result;
 * only new events cause work, so the re-read window does not re-apply the same event for 30 s.
 * <p>Version-carrying kinds (CLAN, MEMBERS, STATE, TAG, BANK) reload the whole clan only when the event version is above the cached one.
 * PROGRESS and MISSIONS do not change clans.version, so they reload just the week data of the clan (missions and member points).
 */
public final class EventPlanner {
    private EventPlanner() {}

    /**
     * @param fullRefresh     clans whose row, members, missions and points must be reloaded
     * @param progressRefresh clans whose week data (missions + member points) must be reloaded
     * @param settingsChanged a new SETTINGS event arrived
     * @param newLastSeq      value to store as last applied seq after the plan has been applied
     * @param seen            every seq in this result, to pass as {@code previouslySeen} next poll
     */
    public record Plan(Set<Long> fullRefresh, Set<Long> progressRefresh, boolean settingsChanged, long newLastSeq, Set<Long> seen) {
        public boolean isEmpty() { return fullRefresh.isEmpty() && progressRefresh.isEmpty() && !settingsChanged; }
    }

    /** @param cachedVersion clanId to cached version, or a negative number when the clan is not cached */
    public static Plan plan(List<ClanEvent> events, long lastSeq, Set<Long> previouslySeen, LongUnaryOperator cachedVersion) {
        Set<Long> full = new LinkedHashSet<>();
        Set<Long> progress = new LinkedHashSet<>();
        Set<Long> seen = new HashSet<>();
        boolean settings = false;
        long maxSeq = lastSeq;
        for (ClanEvent e : events) {
            seen.add(e.seq());
            if (e.seq() > maxSeq) maxSeq = e.seq();
            boolean isNew = e.seq() > lastSeq || !previouslySeen.contains(e.seq());
            if (!isNew) continue;
            if (e.kind() == EventKind.SETTINGS) { settings = true; continue; }
            if (e.clanId() <= 0) continue;
            long cached = cachedVersion.applyAsLong(e.clanId());
            if (e.kind() == EventKind.PROGRESS || e.kind() == EventKind.MISSIONS) {
                if (cached < 0) full.add(e.clanId()); else progress.add(e.clanId());
            } else if (cached < 0 || e.version() > cached) {
                full.add(e.clanId());
            }
        }
        progress.removeAll(full);
        return new Plan(full, progress, settings, maxSeq, seen);
    }
}
