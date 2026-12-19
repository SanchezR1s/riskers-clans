package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.store.PlayerDao;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Join/quit bookkeeping (design 3.1 + 8.3): at most ONE clan_players write per sync.lastSeenMinIntervalMinutes per player.
 * <ul>
 *   <li>The server-thread entry points do O(1) work on a tiny per-player record under a short monitor: no I/O, no waiting on the DB.</li>
 *   <li>Playtime is accumulated in memory and shipped as one delta with the next permitted write, so rapid relogs never lose time
 *       and never multiply writes: a write that is not yet allowed is scheduled on the DB thread for the moment it becomes allowed.</li>
 *   <li>The actual {@code PlayerDao.touch} runs on the DB thread via {@link Database#tx}.</li>
 * </ul>
 * Works on DISPLAY nodes (clan_players is the only table they write for this).
 */
public final class DefaultLastSeenWriter implements LastSeenWriter {
    /** Per-player state. Guarded by its own monitor; every critical section is a handful of field reads/writes. */
    private static final class Pending {
        String name = "";
        boolean online = true;
        long seconds;
        long nextAllowedMs;
        boolean touchWanted;
        boolean scheduled;
    }

    private final Database db;
    private final PlayerDao players;
    private final Supplier<ClansConfig> cfg;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public DefaultLastSeenWriter(Database db, PlayerDao players, Supplier<ClansConfig> cfg) {
        this.db = db;
        this.players = players;
        this.cfg = cfg;
    }

    @Override
    public void onJoin(UUID uuid, String name, boolean onlineMode) {
        Pending p = pending.computeIfAbsent(uuid, k -> new Pending());
        synchronized (p) {
            if (name != null && !name.isEmpty()) p.name = name;
            p.online = onlineMode;
            p.touchWanted = true;
        }
        maybeFlush(uuid, p);
    }

    @Override
    public void onQuit(UUID uuid, long sessionSeconds) {
        Pending p = pending.computeIfAbsent(uuid, k -> new Pending());
        synchronized (p) {
            p.seconds += Math.max(0L, sessionSeconds);
            p.touchWanted = true;
        }
        maybeFlush(uuid, p);
    }

    /** Ships whatever is still pending (module stop). Queues DB work only; never waits. */
    public void flushAllAsync() {
        for (Map.Entry<UUID, Pending> e : pending.entrySet()) {
            Pending p = e.getValue();
            String name;
            boolean online;
            long seconds;
            synchronized (p) {
                if (!p.touchWanted && p.seconds == 0) continue;
                name = p.name;
                online = p.online;
                seconds = p.seconds;
                p.seconds = 0;
                p.touchWanted = false;
            }
            write(e.getKey(), name, online, seconds);
        }
    }

    private void maybeFlush(UUID uuid, Pending p) {
        String name;
        boolean online;
        long seconds;
        long delay = -1L;
        long now = db.clock().nowMillis();
        synchronized (p) {
            if (!p.touchWanted && p.seconds == 0) return;
            if (now >= p.nextAllowedMs) {
                name = p.name;
                online = p.online;
                seconds = p.seconds;
                p.seconds = 0;
                p.touchWanted = false;
                p.nextAllowedMs = now + intervalMs();
            } else {
                if (!p.scheduled) { p.scheduled = true; delay = p.nextAllowedMs - now; }
                name = null;
                online = false;
                seconds = 0;
            }
        }
        if (name != null) {
            write(uuid, name, online, seconds);
        } else if (delay >= 0) {
            db.executor().later(() -> flushScheduled(uuid), delay);
        }
    }

    /** DB thread, at the moment the throttle opens. */
    private void flushScheduled(UUID uuid) {
        Pending p = pending.get(uuid);
        if (p == null) return;
        String name;
        boolean online;
        long seconds;
        synchronized (p) {
            p.scheduled = false;
            if (!p.touchWanted && p.seconds == 0) return;
            name = p.name;
            online = p.online;
            seconds = p.seconds;
            p.seconds = 0;
            p.touchWanted = false;
            p.nextAllowedMs = db.clock().nowMillis() + intervalMs();
        }
        write(uuid, name, online, seconds);
    }

    private void write(UUID uuid, String name, boolean online, long seconds) {
        db.tx(tx -> {
            players.touch(tx, uuid, name, online, seconds);
            return (Void) null;
        }).whenComplete((v, t) -> {
            if (t != null) {
                // the playtime delta is not re-queued: a lost write costs at most one session of play-time, never a duplicate
                ClansMod.LOGGER.debug("[RiskersClans] last_seen de {} no se pudo guardar: {}", uuid, t.toString());
            }
        });
        if (pending.size() > 4096) prune();
    }

    private long intervalMs() {
        return Math.max(1, cfg.get().sync.lastSeenMinIntervalMinutes) * 60_000L;
    }

    /** Drops idle entries so the map cannot grow with every player ever seen. */
    private void prune() {
        long now = db.clock().nowMillis();
        pending.entrySet().removeIf(e -> {
            Pending p = e.getValue();
            synchronized (p) { return !p.touchWanted && p.seconds == 0 && !p.scheduled && now > p.nextAllowedMs; }
        });
    }
}
