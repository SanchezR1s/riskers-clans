package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.Recruiting;

import java.util.UUID;

/** Copy-with for the 37-field ClanRow record, limited to the columns membership touches. Pure. */
final class ClanRowEdit {
    private final ClanRow c;
    private Recruiting recruiting;
    private String motto;
    private UUID leader;
    private long leaderChangedAt, leaderXferUntil, dissolveRequestedAt, disbandedAt, frozenAt;
    private ClanState state;
    private int unpaidWeeks, lastUnpaidWeek;
    private String nameKey, tagKey;

    private ClanRowEdit(ClanRow c) {
        this.c = c;
        recruiting = c.recruiting(); motto = c.motto(); leader = c.leaderUuid();
        leaderChangedAt = c.leaderChangedAt(); leaderXferUntil = c.leaderXferUntil(); dissolveRequestedAt = c.dissolveRequestedAt();
        disbandedAt = c.disbandedAt(); frozenAt = c.frozenAt(); state = c.state();
        unpaidWeeks = c.unpaidWeeks(); lastUnpaidWeek = c.lastUnpaidWeek();
        nameKey = c.nameKey(); tagKey = c.tagKey();
    }

    static ClanRowEdit of(ClanRow c) { return new ClanRowEdit(c); }

    ClanRowEdit recruiting(Recruiting r) { recruiting = r; return this; }
    ClanRowEdit motto(String m) { motto = m; return this; }
    ClanRowEdit leader(UUID u, long changedAt) { leader = u; leaderChangedAt = changedAt; return this; }
    ClanRowEdit leaderXferUntil(long t) { leaderXferUntil = t; return this; }
    ClanRowEdit dissolveRequestedAt(long t) { dissolveRequestedAt = t; return this; }
    ClanRowEdit disbanded(long now) { state = ClanState.DISBANDED; disbandedAt = now; dissolveRequestedAt = 0L; return this; }
    ClanRowEdit restored() { state = ClanState.ACTIVE; disbandedAt = 0L; frozenAt = 0L; unpaidWeeks = 0; lastUnpaidWeek = 0; dissolveRequestedAt = 0L; return this; }

    ClanRowEdit keys(String nameKey, String tagKey) { this.nameKey = nameKey; this.tagKey = tagKey; return this; }

    ClanRow build() {
        return new ClanRow(c.id(), c.name(), nameKey, c.tagText(), tagKey, c.tagSpecJson(), c.tagRenderJson(),
                state, unpaidWeeks, lastUnpaidWeek, c.taxPaidWeek(), c.debt(),
                c.level(), c.xp(), c.xpAppliedWeek(), c.bankDep(), c.bankPrize(),
                leader, c.leaderTier(), c.tierGraceUntil(), c.selectedByRank(),
                recruiting, motto, c.streak(), c.bestStreak(), c.weeklyEffect(), c.weeklyEffectUntil(),
                c.tagChangedAt(), leaderChangedAt, leaderXferUntil, dissolveRequestedAt,
                c.taxHolidayUntil(), c.taxPauseUsedAt(), c.createdAt(), frozenAt, disbandedAt, c.version());
    }
}
