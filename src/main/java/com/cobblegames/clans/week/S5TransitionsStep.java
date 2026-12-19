package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.membership.DisbandService;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.store.Daos;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * S5 Transiciones de estado. The tax engine already moved clans along ACTIVE, GRACE, FROZEN with each missed payment; this step does the rest of
 * the weekly housekeeping: expires finished weekly crown effects and, only when autoDisband is on, soft-disbands clans that reached the 4th unpaid
 * close (with autoDisband off the tax engine only flagged them for staff). Idempotent: it only acts on clans still matching the condition.
 */
final class S5TransitionsStep extends AbstractStep {
    static final int DISBAND_AFTER_UNPAID = 4;

    S5TransitionsStep(Daos daos) { super(daos); }

    @Override public CloseStep step() { return CloseStep.S5_TRANSITIONS; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        List<Long> ids = new ArrayList<>();
        for (ClanRow r : daos.clans().allLive(tx)) ids.add(r.id());
        ids.sort(Long::compare);
        return ids;
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        boolean autoDisband = c.settings().get().autoDisband();
        Optional<DisbandService> disband = c.services().find(DisbandService.class);
        for (Long id : batch) {
            Optional<ClanRow> locked = daos.clans().lockById(tx, id);
            if (locked.isEmpty()) continue;
            ClanRow clan = locked.get();
            if (clan.state() == ClanState.DISBANDED) continue;
            if (autoDisband && disband.isPresent() && clan.state() == ClanState.FROZEN && clan.unpaidWeeks() >= DISBAND_AFTER_UNPAID) {
                disband.get().disbandInTx(tx, clan, "unpaid");
                stat("disbanded", 1);
                continue;
            }
            if (!clan.weeklyEffect().isEmpty() && clan.weeklyEffectUntil() <= tx.now()) {
                ClanRow cleared = WeekClanEdit.withEffect(clan, "", 0L);
                if (daos.clans().updateIfVersion(tx, cleared, clan.version())) {
                    daos.clans().touch(tx, id, EventKind.CLAN);
                    stat("effectsExpired", 1);
                }
            }
        }
    }
}
