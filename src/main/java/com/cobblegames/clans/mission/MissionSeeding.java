package com.cobblegames.clans.mission;

import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.week.MissionGenerator;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Gives a clan its missions for a week when it has none (a clan created mid-week, or the very first week after launch). Shared by the flusher
 * (lazy, current week only) and by week step S6. DB thread, inside the caller's transaction. Race-safe: the clan row is locked FOR UPDATE and the
 * mission table is read again under the lock, and insertMissions is idempotent per (clan, week, slot).
 */
public final class MissionSeeding {
    private MissionSeeding() {}

    public static final long ACTIVE_WINDOW_SECONDS = 14L * 86_400L;

    /** @return true when rows were inserted. */
    public static boolean seed(Tx tx, Daos daos, MissionGenerator generator, MissionPool pool, long clanId, int weekId) throws SQLException {
        if (!daos.weeks().missions(tx, clanId, weekId).isEmpty()) return false;
        Optional<ClanRow> locked = daos.clans().lockById(tx, clanId);
        if (locked.isEmpty()) return false;
        ClanRow clan = locked.get();
        if (clan.state() != ClanState.ACTIVE && clan.state() != ClanState.GRACE) return false;
        if (!daos.weeks().missions(tx, clanId, weekId).isEmpty()) return false;
        List<MemberRow> members = daos.members().byClan(tx, clanId);
        List<MissionRow> rows = generator.generate(weekId, clan, activeMembers(members, tx.now(), pool.generator().activeWindowSeconds()), pool);
        if (rows.isEmpty()) return false;
        daos.weeks().insertMissions(tx, rows);
        daos.clans().touch(tx, clanId, EventKind.MISSIONS);
        return true;
    }

    /**
     * Seeds every live clan that has no missions for {@code weekId} yet (a clan created mid-week that has not scored a point, so the lazy seeding in
     * the flusher never ran for it). Skips a week that exists and is not OPEN. DB thread, one transaction; {@link #seed} re-checks each clan under
     * its lock, so two nodes sweeping at once are harmless.
     * @return the number of clans that received missions.
     */
    public static int seedMissing(Tx tx, Daos daos, MissionGenerator generator, MissionPool pool, int weekId) throws SQLException {
        Optional<com.cobblegames.clans.model.WeekRow> w = daos.weeks().week(tx, weekId);
        if (w.isPresent() && !"OPEN".equals(w.get().status())) return 0;
        java.util.Set<Long> have = new java.util.HashSet<>();
        for (MissionRow m : daos.weeks().missionsForWeek(tx, weekId)) have.add(m.clanId());
        int n = 0;
        for (ClanRow c : daos.clans().allLive(tx)) {
            if (have.contains(c.id())) continue;
            if (c.state() != ClanState.ACTIVE && c.state() != ClanState.GRACE) continue;
            if (seed(tx, daos, generator, pool, c.id(), weekId)) n++;
        }
        return n;
    }

    /** Members seen (or joined) in the last 14 days. The generator applies the minimum of 5. */
    public static int activeMembers(List<MemberRow> members, long now) { return activeMembers(members, now, ACTIVE_WINDOW_SECONDS); }

    public static int activeMembers(List<MemberRow> members, long now, long windowSeconds) {
        int n = 0;
        for (MemberRow m : members) {
            if (m.lastSeen() >= now - windowSeconds || m.joinedAt() >= now - windowSeconds) n++;
        }
        return n;
    }
}
