package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.tax.TaxEngine;
import com.cobblegames.clans.tax.TaxOutcome;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * S4 Impuesto of week T = W+1, AFTER the prizes so a clan that just won can pay. Each clan is one TaxEngine.closeWeek call inside the batch
 * transaction (the engine fences with holdsEpoch on week W, step S4, locks the row and writes the ledger row in the same commit; a duplicate
 * idem_key rolls the whole transaction back). The tax module is fetched lazily from the registry.
 */
final class S4TaxStep extends AbstractStep {
    private final WeekCalendar calendar;

    S4TaxStep(Daos daos, WeekCalendar calendar) {
        super(daos);
        this.calendar = calendar;
    }

    @Override public CloseStep step() { return CloseStep.S4_TAX; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        List<Long> ids = new ArrayList<>();
        for (ClanRow r : daos.clans().allLive(tx)) ids.add(r.id());
        ids.sort(Long::compare);
        return ids;
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        TaxEngine tax = c.services().require(TaxEngine.class);
        int weekT = calendar.next(c.weekId());
        for (Long id : batch) {
            TaxOutcome o = tax.closeWeek(tx, id, weekT, c.ownerEpoch(), c.dryRun());
            stat(o.name(), 1);
        }
    }
}
