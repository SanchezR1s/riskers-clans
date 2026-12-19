package com.cobblegames.clans.week;

import com.cobblegames.clans.model.ClanRow;

/** Record "withers" for the columns the weekly close owns (bank_prize, xp, streak, weekly effect). Every other column is copied untouched. */
final class WeekClanEdit {
    private WeekClanEdit() {}

    static ClanRow afterWeek(ClanRow r, long addBankPrize, long addXp, int xpAppliedWeek, int streak, int bestStreak, String effect, long effectUntil) {
        return new ClanRow(r.id(), r.name(), r.nameKey(), r.tagText(), r.tagKey(), r.tagSpecJson(), r.tagRenderJson(),
                r.state(), r.unpaidWeeks(), r.lastUnpaidWeek(), r.taxPaidWeek(), r.debt(),
                r.level(), r.xp() + addXp, xpAppliedWeek, r.bankDep(), r.bankPrize() + addBankPrize,
                r.leaderUuid(), r.leaderTier(), r.tierGraceUntil(), r.selectedByRank(),
                r.recruiting(), r.motto(), streak, bestStreak, effect, effectUntil,
                r.tagChangedAt(), r.leaderChangedAt(), r.leaderXferUntil(), r.dissolveRequestedAt(),
                r.taxHolidayUntil(), r.taxPauseUsedAt(), r.createdAt(), r.frozenAt(), r.disbandedAt(), r.version());
    }

    static ClanRow withEffect(ClanRow r, String effect, long effectUntil) {
        return new ClanRow(r.id(), r.name(), r.nameKey(), r.tagText(), r.tagKey(), r.tagSpecJson(), r.tagRenderJson(),
                r.state(), r.unpaidWeeks(), r.lastUnpaidWeek(), r.taxPaidWeek(), r.debt(),
                r.level(), r.xp(), r.xpAppliedWeek(), r.bankDep(), r.bankPrize(),
                r.leaderUuid(), r.leaderTier(), r.tierGraceUntil(), r.selectedByRank(),
                r.recruiting(), r.motto(), r.streak(), r.bestStreak(), effect, effectUntil,
                r.tagChangedAt(), r.leaderChangedAt(), r.leaderXferUntil(), r.dissolveRequestedAt(),
                r.taxHolidayUntil(), r.taxPauseUsedAt(), r.createdAt(), r.frozenAt(), r.disbandedAt(), r.version());
    }
}
