package com.cobblegames.clans.week;

import com.cobblegames.clans.model.MissionType;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.EnumMap;
import java.util.Map;

/** Tolerant JSON helpers for points_by_type and result_json. Never throws: a bad document reads as empty. Pure. */
public final class WeekJson {
    private WeekJson() {}

    public static JsonObject obj(String json) {
        if (json == null || json.isBlank()) return new JsonObject();
        try {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException ex) {
            return new JsonObject();
        }
    }

    public static Map<MissionType, Long> byType(String json) {
        Map<MissionType, Long> out = new EnumMap<>(MissionType.class);
        JsonObject o = obj(json);
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            try {
                out.put(MissionType.valueOf(e.getKey()), e.getValue().getAsLong());
            } catch (RuntimeException ignored) {
                // unknown type from a newer jar, or a non-number
            }
        }
        return out;
    }

    public static long getLong(JsonObject o, String key, long def) {
        try {
            return o.has(key) ? o.get(key).getAsLong() : def;
        } catch (RuntimeException e) {
            return def;
        }
    }

    public static int getInt(JsonObject o, String key, int def) { return (int) getLong(o, key, def); }

    public static boolean getBool(JsonObject o, String key, boolean def) {
        try {
            return o.has(key) ? o.get(key).getAsBoolean() : def;
        } catch (RuntimeException e) {
            return def;
        }
    }
}
