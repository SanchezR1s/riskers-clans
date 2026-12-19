package com.cobblegames.clans.tax;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.store.ClanDao;

import java.sql.SQLException;

/**
 * Copy-on-write helper for the 37-field {@link ClanRow} record: set only what changes, everything else is copied from the base.
 * {@link #commit} is the one way tax and bank persist a changed clan (optimistic update, then touch for the sync event).
 */
public final class ClanRowEdit {
    private final ClanRow b;
    private ClanState state;
    private int unpaidWeeks;
    private int lastUnpaidWeek;
    private int taxPaidWeek;
    private long debt;
    private int level;
    private long bankDep;
    private long bankPrize;
    private long taxHolidayUntil;
    private long taxPauseUsedAt;
    private long frozenAt;

    private ClanRowEdit(ClanRow b) {
        this.b = b;
        state = b.state();
        unpaidWeeks = b.unpaidWeeks();
        lastUnpaidWeek = b.lastUnpaidWeek();
        taxPaidWeek = b.taxPaidWeek();
        debt = b.debt();
        level = b.level();
        bankDep = b.bankDep();
        bankPrize = b.bankPrize();
        taxHolidayUntil = b.taxHolidayUntil();
        taxPauseUsedAt = b.taxPauseUsedAt();
        frozenAt = b.frozenAt();
    }

    public static ClanRowEdit of(ClanRow base) { return new ClanRowEdit(base); }

    public ClanRowEdit state(ClanState v) { state = v; return this; }
    public ClanRowEdit unpaidWeeks(int v) { unpaidWeeks = v; return this; }
    public ClanRowEdit lastUnpaidWeek(int v) { lastUnpaidWeek = v; return this; }
    public ClanRowEdit taxPaidWeek(int v) { taxPaidWeek = v; return this; }
    public ClanRowEdit debt(long v) { debt = v; return this; }
    public ClanRowEdit level(int v) { level = v; return this; }
    public ClanRowEdit bankDep(long v) { bankDep = v; return this; }
    public ClanRowEdit bankPrize(long v) { bankPrize = v; return this; }
    public ClanRowEdit taxHolidayUntil(long v) { taxHolidayUntil = v; return this; }
    public ClanRowEdit taxPauseUsedAt(long v) { taxPauseUsedAt = v; return this; }
    public ClanRowEdit frozenAt(long v) { frozenAt = v; return this; }

    /** The new row keeps the base version: that is the value updateIfVersion compares against. */
    public ClanRow build() {
        return new ClanRow(b.id(), b.name(), b.nameKey(), b.tagText(), b.tagKey(), b.tagSpecJson(), b.tagRenderJson(),
                state, unpaidWeeks, lastUnpaidWeek, taxPaidWeek, debt,
                level, b.xp(), b.xpAppliedWeek(), bankDep, bankPrize,
                b.leaderUuid(), b.leaderTier(), b.tierGraceUntil(), b.selectedByRank(),
                b.recruiting(), b.motto(), b.streak(), b.bestStreak(), b.weeklyEffect(), b.weeklyEffectUntil(),
                b.tagChangedAt(), b.leaderChangedAt(), b.leaderXferUntil(), b.dissolveRequestedAt(),
                taxHolidayUntil, taxPauseUsedAt, b.createdAt(), frozenAt, b.disbandedAt(), b.version());
    }

    /**
     * Persists {@code after} (built from {@code before}) inside the caller's transaction: optimistic update, then a version bump plus
     * clan_events row so other nodes see it. The clan row must already be locked by the caller, so a version conflict is a bug and
     * aborts the whole transaction.
     */
    public static void commit(Tx tx, ClanDao clans, ClanRow before, ClanRow after, EventKind kind) throws SQLException {
        if (!clans.updateIfVersion(tx, after, before.version())) {
            throw new IllegalStateException("clan " + before.id() + " version conflict under row lock");
        }
        clans.touch(tx, before.id(), kind);
    }
}
