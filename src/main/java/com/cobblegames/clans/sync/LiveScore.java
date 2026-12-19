package com.cobblegames.clans.sync;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.SettingKeys;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.List;
import java.util.Map;

/**
 * PROVISIONAL in-week score used only to order the snapshot's ranking while the week is open (design 6.6 shape: sum of min(ptc, 600) over
 * qualified members, divided by sqrt(Nq / 10)). "Qualified" here means personal goal met (total PtC and distinct mission types from
 * clan_settings); play-time and time-in-clan checks belong to the week module's Eligibility and are applied at the weekly close, which
 * remains the authoritative ranking. Pure.
 */
public final class LiveScore {
    private LiveScore() {}

    public static final long PER_PERSON_CAP = 600L;

    public static double score(List<MemberWeekRow> members, ClanSettings s) {
        if (members == null || members.isEmpty()) return 0.0;
        long goal = s.num(SettingKeys.PERSONAL_GOAL_PTC);
        long perType = s.num(SettingKeys.PERSONAL_GOAL_PER_TYPE);
        long minTypes = s.num(SettingKeys.PERSONAL_GOAL_MIN_TYPES);
        long sum = 0L;
        int nq = 0;
        for (MemberWeekRow m : members) {
            if (m.points() <= 0) continue;
            if (!qualifies(m, goal, perType, minTypes)) continue;
            sum += Math.min(m.points(), com.cobblegames.clans.config.LiveRules.get().rankMemberCap());
            nq++;
        }
        if (nq == 0) return 0.0;
        return sum / Math.sqrt(Math.max(nq, 1) / com.cobblegames.clans.config.LiveRules.get().rankNormalizeN());
    }

    static boolean qualifies(MemberWeekRow m, long goal, long perType, long minTypes) {
        if (m.points() < goal) return false;
        if (minTypes <= 0) return true;
        return typesAtLeast(m.pointsByTypeJson(), perType) >= minTypes;
    }

    /** Number of mission types in the points_by_type JSON object whose value is at least {@code threshold}. */
    static int typesAtLeast(String json, long threshold) {
        if (json == null || json.isBlank()) return 0;
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonObject()) return 0;
            JsonObject o = e.getAsJsonObject();
            int n = 0;
            for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                try { if (en.getValue().getAsLong() >= threshold) n++; } catch (RuntimeException ignored) { }
            }
            return n;
        } catch (RuntimeException ex) {
            return 0;
        }
    }
}
