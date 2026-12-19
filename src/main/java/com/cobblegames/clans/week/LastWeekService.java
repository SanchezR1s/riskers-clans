package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.WeekIds;
import com.google.gson.JsonObject;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Read-only view of the clan's result in the previous closed week (clan_weeks / clan_week_clan / clan_week_member). Runs on the DB thread
 * through {@link Database#read}; the caller replies with MainThread.apply. Works on every node mode (SELECT only).
 */
public final class LastWeekService {
    /** Everything the chat view needs; {@code found=false} = the clan has no row for that week (created later, or the close has not run yet). */
    public record View(boolean found, int weekId, String clanName, Division division, int rankPos, int clansInDivision, double score,
                       int missionsDone, int missionsTotal, boolean hasRival, boolean rivalWon, String rivalName,
                       boolean hasPersonal, long personalPoints, boolean quotaMet) {
        static View none(int weekId) { return new View(false, weekId, "", Division.BRONZE, 0, 0, 0, 0, 0, false, false, "", false, 0, false); }
    }

    private final Database db;
    private final Daos daos;
    private final Supplier<ZoneId> zone;

    public LastWeekService(Database db, Daos daos, Supplier<ZoneId> zone) {
        this.db = db;
        this.daos = daos;
        this.zone = zone;
    }

    public CompletableFuture<View> forClan(long clanId, String clanName, UUID player) {
        return db.read(tx -> {
            int week = WeekIds.previous(WeekIds.current(db.clock().nowSeconds(), zone.get()));
            Optional<ClanWeekRow> ocw = daos.weeks().clanWeek(tx, week, clanId);
            if (ocw.isEmpty()) return View.none(week);
            ClanWeekRow cw = ocw.get();
            JsonObject json = WeekJson.obj(cw.resultJson());
            int inDiv = 0;
            for (ClanWeekRow r : daos.weeks().clanWeeks(tx, week)) if (r.division() == cw.division() && r.rankPos() > 0) inDiv++;
            String rival = "";
            if (cw.rivalId() != 0L) rival = daos.clans().byId(tx, cw.rivalId()).map(c -> c.name()).orElse("");
            boolean personal = false;
            long pts = 0;
            boolean met = false;
            List<MemberWeekRow> mine = daos.weeks().members(tx, clanId, week);
            for (MemberWeekRow m : mine) {
                if (m.uuid().equals(player)) { personal = true; pts = m.points(); met = m.quotaMet(); }
            }
            return new View(true, week, clanName, cw.division(), cw.rankPos(), inDiv, cw.score(),
                    WeekJson.getInt(json, "missionsDone", 0), WeekJson.getInt(json, "missionsTotal", 0),
                    cw.rivalId() != 0L, WeekJson.getBool(json, "rivalWon", false), rival, personal, pts, met);
        });
    }
}
