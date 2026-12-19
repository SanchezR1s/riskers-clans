package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanRow;

/** Record "withers" for the columns the tag module owns. Every other column is copied untouched. */
final class ClanRows {
    private ClanRows() {}

    static ClanRow withTier(ClanRow r, String tagSpecJson, String tagRenderJson, int leaderTier, long graceUntil, String selectedByRank) {
        return new ClanRow(r.id(), r.name(), r.nameKey(), r.tagText(), r.tagKey(), tagSpecJson, tagRenderJson,
                r.state(), r.unpaidWeeks(), r.lastUnpaidWeek(), r.taxPaidWeek(), r.debt(),
                r.level(), r.xp(), r.xpAppliedWeek(), r.bankDep(), r.bankPrize(),
                r.leaderUuid(), leaderTier, graceUntil, selectedByRank,
                r.recruiting(), r.motto(), r.streak(), r.bestStreak(), r.weeklyEffect(), r.weeklyEffectUntil(),
                r.tagChangedAt(), r.leaderChangedAt(), r.leaderXferUntil(), r.dissolveRequestedAt(),
                r.taxHolidayUntil(), r.taxPauseUsedAt(), r.createdAt(), r.frozenAt(), r.disbandedAt(), r.version());
    }

    static ClanRow withTag(ClanRow r, String tagText, String tagKey, String tagSpecJson, String tagRenderJson,
                           int leaderTier, long graceUntil, String selectedByRank, long tagChangedAt) {
        return new ClanRow(r.id(), r.name(), r.nameKey(), tagText, tagKey, tagSpecJson, tagRenderJson,
                r.state(), r.unpaidWeeks(), r.lastUnpaidWeek(), r.taxPaidWeek(), r.debt(),
                r.level(), r.xp(), r.xpAppliedWeek(), r.bankDep(), r.bankPrize(),
                r.leaderUuid(), leaderTier, graceUntil, selectedByRank,
                r.recruiting(), r.motto(), r.streak(), r.bestStreak(), r.weeklyEffect(), r.weeklyEffectUntil(),
                tagChangedAt, r.leaderChangedAt(), r.leaderXferUntil(), r.dissolveRequestedAt(),
                r.taxHolidayUntil(), r.taxPauseUsedAt(), r.createdAt(), r.frozenAt(), r.disbandedAt(), r.version());
    }

    static ClanRow withName(ClanRow r, String name, String nameKey) {
        return new ClanRow(r.id(), name, nameKey, r.tagText(), r.tagKey(), r.tagSpecJson(), r.tagRenderJson(),
                r.state(), r.unpaidWeeks(), r.lastUnpaidWeek(), r.taxPaidWeek(), r.debt(),
                r.level(), r.xp(), r.xpAppliedWeek(), r.bankDep(), r.bankPrize(),
                r.leaderUuid(), r.leaderTier(), r.tierGraceUntil(), r.selectedByRank(),
                r.recruiting(), r.motto(), r.streak(), r.bestStreak(), r.weeklyEffect(), r.weeklyEffectUntil(),
                r.tagChangedAt(), r.leaderChangedAt(), r.leaderXferUntil(), r.dissolveRequestedAt(),
                r.taxHolidayUntil(), r.taxPauseUsedAt(), r.createdAt(), r.frozenAt(), r.disbandedAt(), r.version());
    }
}
