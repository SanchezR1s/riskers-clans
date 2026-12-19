package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.SettingKeys;

import java.util.Map;

/** Pure definitions, one place (design 6.4). */
public final class Eligibility {
    private Eligibility() {}

    public record Inputs(long networkPlaytimeS, long secondsInClan, boolean inOpeningSnapshot, Map<MissionType, Long> pointsByType, boolean onlineMode) {}

    private static final long HOUR = 3600L;

    /** Qualified = playtime &gt;= 2 h, &gt;= 24 h in clan (or in the opening snapshot), and the personal goal met (200 PtC with &gt;= 40 in at least 2 types). */
    public static boolean qualified(Inputs in, ClanSettings s) {
        long minPlay = WeekTuning.num(s, WeekTuning.MIN_PLAYTIME_H, 2) * HOUR;
        long minClan = WeekTuning.num(s, WeekTuning.MIN_CLAN_H, 24) * HOUR;
        if (in.networkPlaytimeS() < minPlay) return false;
        if (!in.inOpeningSnapshot() && in.secondsInClan() < minClan) return false;
        return personalGoalMet(in.pointsByType(), s);
    }

    /** Item prizes additionally need &gt;= 10 h total, online-mode UUID or &gt;= 10 h real time. */
    public static boolean itemEligible(Inputs in, ClanSettings s) {
        if (!qualified(in, s)) return false;
        long itemMin = WeekTuning.num(s, WeekTuning.ITEM_MIN_PLAYTIME_H, 10) * HOUR;
        if (in.networkPlaytimeS() < itemMin) return false;
        return !com.cobblegames.clans.config.LiveRules.get().itemRequireOnlineMode() || in.onlineMode();
    }

    /**
     * Personal goal: total PtC &gt;= personalGoalPtc AND at least personalGoalMinTypes distinct mission types with &gt;= personalGoalPerType each.
     * GRAN_META is the clan aggregate, never a personal type.
     */
    public static boolean personalGoalMet(Map<MissionType, Long> byType, ClanSettings s) {
        if (byType == null) return false;
        long goal = s.num(SettingKeys.PERSONAL_GOAL_PTC);
        long perType = s.num(SettingKeys.PERSONAL_GOAL_PER_TYPE);
        long minTypes = s.num(SettingKeys.PERSONAL_GOAL_MIN_TYPES);
        long total = 0;
        int types = 0;
        for (Map.Entry<MissionType, Long> e : byType.entrySet()) {
            if (e.getKey() == MissionType.GRAN_META || e.getValue() == null) continue;
            total += e.getValue();
            if (e.getValue() >= perType) types++;
        }
        return total >= goal && types >= minTypes;
    }

    /** PtC still missing for the goal, for the "Te faltan N PtC" line. 0 when met. */
    public static long missingPtc(Map<MissionType, Long> byType, ClanSettings s) {
        long goal = s.num(SettingKeys.PERSONAL_GOAL_PTC);
        long total = 0;
        if (byType != null) {
            for (Map.Entry<MissionType, Long> e : byType.entrySet()) {
                if (e.getKey() != MissionType.GRAN_META && e.getValue() != null) total += e.getValue();
            }
        }
        return Math.max(0L, goal - total);
    }
}
