package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;

/**
 * Typed reads of clan_settings keys that belong to the weekly cycle and are NOT in SettingKeys (shared model). The DB row wins, the default here
 * is used when the row is missing, so a fresh database works without a seed migration. Pure.
 */
public final class WeekTuning {
    private WeekTuning() {}

    public static final String MIN_PLAYTIME_H = "qualifyMinPlaytimeHours";
    public static final String MIN_CLAN_H = "qualifyMinClanHours";
    public static final String ITEM_MIN_PLAYTIME_H = "itemMinPlaytimeHours";
    public static final String MISSION_PRIZE = "missionPrize";
    public static final String ALL_MISSIONS_BONUS = "allMissionsBonus";
    public static final String GOAL_BONUS_PER_MEMBER = "goalBonusPerMember";
    public static final String RANK_PRIZE_GOLD = "rankPrizeGold";
    public static final String RANK_PRIZE_SILVER = "rankPrizeSilver";
    public static final String RANK_PRIZE_BRONZE = "rankPrizeBronze";
    public static final String XP_PER_MISSION = "xpPerMission";
    public static final String XP_ALL_MISSIONS = "xpAllMissions";
    public static final String XP_RANK = "xpRank";
    public static final String XP_RIVAL_PCT = "xpRivalWinPct";
    public static final String XP_STREAK_PCT = "xpStreakPctPerWeek";
    public static final String XP_STREAK_MAX_PCT = "xpStreakMaxPct";
    public static final String HAPPY_HOUR_ENABLED = "happyHourEnabled";
    public static final String HAPPY_HOUR_PCT = "happyHourPct";
    public static final String ITEM_PRESET_PREFIX = "prizePreset.";
    public static final String PRIZE_MAX_AGE_DAYS = "prizeMaxAgeDays";

    public static long num(ClanSettings s, String key, long def) {
        String v = s.raw().get(key);
        if (v == null || v.isBlank()) return def;
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    public static boolean bool(ClanSettings s, String key, boolean def) {
        String v = s.raw().get(key);
        if (v == null || v.isBlank()) return def;
        return Boolean.parseBoolean(v.trim());
    }

    /** csv of longs with a default array; a short csv is padded with its last value. */
    public static long[] csv(ClanSettings s, String key, long[] def) {
        String v = s.raw().get(key);
        if (v == null || v.isBlank()) return def.clone();
        String[] parts = v.split(",");
        long[] out = new long[def.length];
        for (int i = 0; i < out.length; i++) {
            String p = parts[Math.min(i, parts.length - 1)].trim();
            try { out[i] = Long.parseLong(p); } catch (NumberFormatException e) { out[i] = def[i]; }
        }
        return out;
    }

    public static String str(ClanSettings s, String key, String def) {
        String v = s.raw().get(key);
        return v == null || v.isBlank() ? def : v.trim();
    }
}
