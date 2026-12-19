package com.cobblegames.clans.xp;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.store.Daos;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.List;

/** Reads of the second, independent ledger: the XP_LIVE rows of clan_audit (cumulative {@code t} per clan-week). */
public final class LiveXpLedger {
    private LiveXpLedger() {}

    /**
     * Highest cumulative t written for (clan, week) by XP_LIVE audit rows. The query is filtered by week (the detail starts with {"week":W,), so credit
     * already written for the NEXT week (S6 seeds it minutes after the close) never hides the rows of W.
     */
    public static long auditMax(Daos daos, Tx tx, long clanId, int week) throws SQLException {
        List<AuditEntry> rows = daos.audit().byClanActionDetailPrefix(tx, clanId, LiveXp.AUDIT_ACTION, "{\"week\":" + week + ",", 5);
        long max = 0L;
        for (AuditEntry e : rows) {
            JsonObject o = com.cobblegames.clans.week.WeekJson.obj(e.detailJson());
            if (com.cobblegames.clans.week.WeekJson.getInt(o, "week", 0) != week) continue;
            max = Math.max(max, com.cobblegames.clans.week.WeekJson.getLong(o, "t", 0L));
        }
        return max;
    }
}
