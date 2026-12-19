package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.store.Daos;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * S1 Sellar W: the week row goes OPEN to SEALED. From then on the mission flusher treats any delta for W as late (dropped and audited), so the
 * numbers S2..S3 read are final. Idempotent: an already sealed or closed week is left alone (sealed_at is never moved).
 */
final class S1SealStep extends AbstractStep {
    private final WeekCalendar calendar;

    S1SealStep(Daos daos, WeekCalendar calendar) {
        super(daos);
        this.calendar = calendar;
    }

    @Override public CloseStep step() { return CloseStep.S1_SEAL; }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        Optional<WeekRow> cur = daos.weeks().week(tx, c.weekId());
        WeekRow row = cur.orElse(new WeekRow(c.weekId(), "[]", "OPEN", calendar.startOf(c.weekId()), 0L, 0L));
        if ("SEALED".equals(row.status()) || "CLOSED".equals(row.status())) {
            stat("already", 1);
            return;
        }
        daos.weeks().upsertWeek(tx, new WeekRow(row.weekId(), row.missionSetJson(), "SEALED", row.openedAt(), 0L, tx.now()));
        stat("sealed", 1);
    }
}
