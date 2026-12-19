package com.cobblegames.clans.mission;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.node.MainThread;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * MAZMORRAS feed (0.1.4). DawnDungeons has no completion hook (rewards are random draws, quests give items only), but it keeps every player's
 * finished-run count in {@code world/data/dawndungeons_profiles.json} ({@code profiles[].playerId / clears}). Every
 * {@code dungeons.pollSeconds} this reads that file ON THE DB THREAD, diffs each player's clears against the previous read and hands the new
 * clears to the sink on the server thread (one recordExternal per player, the same entry the Gyms hook uses), worth pointsPerEvent each.
 * The first read only sets the baseline, so old clears never count. 0 = off (tuning.json, live). Missing / half-written file = skip this round.
 */
public final class DungeonClearsWatcher {
    public static final String FILE = "world/data/dawndungeons_profiles.json";

    private final MissionEventSink sink;
    private final JsonMissionPool pool;
    private final Path file;
    /** DB thread only. null = no baseline yet. */
    private Map<UUID, Long> last;
    private volatile com.cobblegames.clans.util.Periodic task;

    public DungeonClearsWatcher(MissionEventSink sink, JsonMissionPool pool, Path file) {
        this.sink = sink;
        this.pool = pool;
        this.file = file;
    }

    public void start(DbExecutor exec) {
        task = exec.periodic(this::pollSafe, Tuning.current().ms(Tuning.DUNGEONS_POLL_FIRST),
                () -> { long p = Tuning.current().get(Tuning.DUNGEONS_POLL); return (p <= 0 ? 60 : p) * 1000L; }, 10_000L, 3_600_000L);
    }

    public void stop() {
        com.cobblegames.clans.util.Periodic t = task;
        if (t != null) t.stop();
    }

    private void pollSafe() {
        try {
            poll();
        } catch (Throwable t) {
            ClansMod.LOGGER.debug("[RiskersClans] mazmorras: lectura omitida: {}", t.toString());
        }
    }

    /** One round. Package-private for tests. */
    void poll() throws Exception {
        if (Tuning.current().get(Tuning.DUNGEONS_POLL) <= 0) {
            last = null;   // switched off: forget the baseline, so turning it back on never credits the clears made meanwhile
            return;
        }
        if (!Files.isRegularFile(file)) return;
        Map<UUID, Long> now;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            now = parse(JsonParser.parseReader(r));
        }
        Map<UUID, Long> prev = last;
        last = now;
        if (prev == null) {
            ClansMod.LOGGER.info("[RiskersClans] mazmorras: base tomada de {} ({} perfiles)", file.getFileName(), now.size());
            return;
        }
        Map<UUID, Long> gained = diff(prev, now);
        if (gained.isEmpty()) return;
        JsonMissionPool.Def d = pool.raw(MissionType.MAZMORRAS);
        if (d == null || !d.launchEnabled() || d.pointsPerEvent() <= 0) return;
        int ppe = d.pointsPerEvent();
        MainThread.post(() -> gained.forEach((uuid, n) -> sink.recordExternal(uuid, MissionType.MAZMORRAS, n * ppe, 0L, "dawndungeons")));
        ClansMod.LOGGER.info("[RiskersClans] mazmorras: {} jugador(es) completaron mazmorras ({} en total)", gained.size(),
                gained.values().stream().mapToLong(Long::longValue).sum());
    }

    static Map<UUID, Long> parse(JsonElement root) {
        Map<UUID, Long> m = new HashMap<>();
        if (!root.isJsonObject() || !root.getAsJsonObject().has("profiles")) throw new IllegalStateException("sin profiles");
        for (JsonElement e : root.getAsJsonObject().getAsJsonArray("profiles")) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            try {
                m.put(UUID.fromString(o.get("playerId").getAsString()), o.get("clears").getAsLong());
            } catch (RuntimeException ignored) {
                // a profile without id or clears is skipped, the rest still count
            }
        }
        return m;
    }

    /** New clears per player; a player seen for the first time counts from 0, a lower count (profile reset) counts nothing. */
    static Map<UUID, Long> diff(Map<UUID, Long> prev, Map<UUID, Long> now) {
        Map<UUID, Long> out = new HashMap<>();
        now.forEach((u, c) -> {
            long before = prev.getOrDefault(u, 0L);
            if (c > before) out.put(u, Math.min(c - before, 10L));   // at most 10 per round: a corrupt jump can't flood the mission
        });
        return out;
    }
}
