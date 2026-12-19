package com.cobblegames.clans.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The dimension blacklist of RiskersEssentialsGuard (config/cobblegames-essentials-guard.json, key blockedTeleportDimensions), so the clan
 * base follows the same closed-zone list as every EEssentials teleport. The file is read by {@link #reload} on the DB thread (periodic, only
 * when its modified time changed); the server thread only does a volatile read of the resulting set. Missing / broken file = the last good set.
 */
public final class GuardBlacklist {
    private volatile Set<String> dims = Set.of();
    private long lastModified = Long.MIN_VALUE;

    public Set<String> dimensions() { return dims; }

    /** DB thread. Returns true when the set changed. */
    public boolean reload(Path file) {
        try {
            if (file == null || !Files.isRegularFile(file)) {
                if (lastModified != Long.MIN_VALUE) { lastModified = Long.MIN_VALUE; dims = Set.of(); return true; }
                return false;
            }
            long mod = Files.getLastModifiedTime(file).toMillis();
            if (mod == lastModified) return false;
            Set<String> next = parse(Files.readString(file, StandardCharsets.UTF_8));
            lastModified = mod;
            boolean changed = !next.equals(dims);
            dims = next;
            return changed;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static Set<String> parse(String json) {
        Set<String> out = new LinkedHashSet<>();
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) return out;
        JsonObject o = root.getAsJsonObject();
        JsonElement el = o.get("blockedTeleportDimensions");
        if (el == null || !el.isJsonArray()) return out;
        JsonArray a = el.getAsJsonArray();
        for (JsonElement e : a) {
            if (!e.isJsonPrimitive()) continue;
            String s = e.getAsString().trim().toLowerCase(Locale.ROOT);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
