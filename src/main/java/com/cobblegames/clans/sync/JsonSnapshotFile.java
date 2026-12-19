package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.MissionView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * cache-snapshot.json: atomic write (tmp + move) of the whole snapshot, read once at boot when the DB is unreachable (design 3.3).
 * Hand-rolled JSON (no reflection over records) so the file format stays stable across Gson versions. Disk IO: callers run on the DB thread.
 * A snapshot read from here is ALWAYS returned with stale=true: it is a display fallback, never trusted after the DB answers.
 */
public final class JsonSnapshotFile implements SnapshotFile {
    static final int FORMAT = 1;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private final Path file;

    public JsonSnapshotFile(Path file) { this.file = file; }

    @Override
    public void write(ClanSnapshot s) throws IOException {
        ConfigManager.writeAtomic(file, GSON.toJson(toJson(s)));
    }

    @Override
    public Optional<ClanSnapshot> read() {
        if (!Files.exists(file)) return Optional.empty();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement e = JsonParser.parseReader(r);
            if (!e.isJsonObject()) return Optional.empty();
            return fromJson(e.getAsJsonObject());
        } catch (IOException | RuntimeException ex) {
            ClansMod.LOGGER.warn("[RiskersClans] cache-snapshot.json ilegible, se ignora: {}", ex.toString());
            return Optional.empty();
        }
    }

    // ---- encode --------------------------------------------------------------------------------------------------------------

    static JsonObject toJson(ClanSnapshot s) {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("lastSeq", s.lastSeq());
        o.addProperty("builtAtMs", s.builtAtMs());
        JsonArray clans = new JsonArray();
        for (ClanView v : s.clans().values()) clans.add(clanToJson(v));
        o.add("clans", clans);
        JsonArray players = new JsonArray();
        for (PlayerClanView p : s.players().values()) {
            JsonObject j = new JsonObject();
            j.addProperty("uuid", p.uuid().toString());
            j.addProperty("clanId", p.clanId());
            j.addProperty("role", p.role().name());
            j.add("tag", tagToJson(p.tag()));
            j.addProperty("clanVersion", p.clanVersion());
            j.addProperty("joinedAt", p.joinedAt());
            players.add(j);
        }
        o.add("players", players);
        JsonArray ranking = new JsonArray();
        for (Long id : s.ranking()) ranking.add(id);
        o.add("ranking", ranking);
        return o;
    }

    private static JsonObject clanToJson(ClanView v) {
        JsonObject j = new JsonObject();
        j.addProperty("id", v.id());
        j.addProperty("name", v.name());
        j.add("tag", tagToJson(v.tag()));
        j.addProperty("state", v.state().name());
        j.addProperty("level", v.level());
        j.addProperty("xp", v.xp());
        j.addProperty("maxSlots", v.maxSlots());
        j.addProperty("memberCount", v.memberCount());
        j.addProperty("bankDep", v.bankDep());
        j.addProperty("bankPrize", v.bankPrize());
        j.addProperty("leaderUuid", v.leaderUuid().toString());
        j.addProperty("leaderName", v.leaderName());
        j.addProperty("recruiting", v.recruiting().name());
        j.addProperty("motto", v.motto());
        j.addProperty("streak", v.streak());
        j.addProperty("division", v.division().name());
        j.addProperty("rankPos", v.rankPos());
        j.addProperty("nextTax", v.nextTax());
        JsonArray ms = new JsonArray();
        for (MissionView m : v.missions()) {
            JsonObject mj = new JsonObject();
            mj.addProperty("slot", m.slot());
            mj.addProperty("type", m.type().name());
            mj.addProperty("target", m.target());
            mj.addProperty("progress", m.progress());
            mj.addProperty("ppu", m.pointsPerUnit());
            ms.add(mj);
        }
        j.add("missions", ms);
        JsonArray mem = new JsonArray();
        for (UUID u : v.memberUuids()) mem.add(u.toString());
        j.add("members", mem);
        j.addProperty("version", v.version());
        j.addProperty("score", v.score());
        j.addProperty("dissolveRequestedAt", v.dissolveRequestedAt());
        j.addProperty("unpaidWeeks", v.unpaidWeeks());
        j.addProperty("weeklyEffect", v.weeklyEffect() == null ? "" : v.weeklyEffect());
        j.addProperty("weeklyEffectUntil", v.weeklyEffectUntil());
        if (v.tagSpec() != null) {
            TagSpec t = v.tagSpec();
            JsonObject ts = new JsonObject();
            ts.addProperty("text", t.text());
            ts.addProperty("emoji", t.emoji());
            ts.addProperty("bracket", t.bracket());
            ts.addProperty("color", t.color());
            ts.addProperty("effect", t.effect());
            ts.addProperty("nameColor", t.nameColor());
            j.add("tagSpec", ts);
        }
        JsonArray mv = new JsonArray();
        for (ClanView.MemberView m : v.members()) {
            JsonObject mo = new JsonObject();
            mo.addProperty("uuid", m.uuid().toString());
            mo.addProperty("name", m.name());
            mo.addProperty("role", m.role().name());
            mo.addProperty("lastSeen", m.lastSeen());
            mo.addProperty("weekPoints", m.weekPoints());
            mo.addProperty("eligible", m.eligible());
            mv.add(mo);
        }
        j.add("memberViews", mv);
        return j;
    }

    private static JsonObject tagToJson(TagRender t) {
        JsonObject j = new JsonObject();
        j.addProperty("chat", t.chat());
        j.addProperty("tab", t.tab());
        j.addProperty("nametag", t.nametag());
        j.addProperty("plain", t.plain());
        return j;
    }

    // ---- decode --------------------------------------------------------------------------------------------------------------

    static Optional<ClanSnapshot> fromJson(JsonObject o) {
        if (!o.has("format") || o.get("format").getAsInt() != FORMAT) return Optional.empty();
        Map<Long, ClanView> clans = new HashMap<>();
        Map<String, Long> byName = new HashMap<>();
        for (JsonElement e : o.getAsJsonArray("clans")) {
            ClanView v = clanFromJson(e.getAsJsonObject());
            clans.put(v.id(), v);
        }
        Map<UUID, PlayerClanView> players = new HashMap<>();
        for (JsonElement e : o.getAsJsonArray("players")) {
            JsonObject j = e.getAsJsonObject();
            UUID u = UUID.fromString(j.get("uuid").getAsString());
            players.put(u, new PlayerClanView(u, j.get("clanId").getAsLong(), ClanRole.valueOf(j.get("role").getAsString()),
                    tagFromJson(j.getAsJsonObject("tag")), j.get("clanVersion").getAsLong(),
                    j.has("joinedAt") ? j.get("joinedAt").getAsLong() : 0L));
        }
        List<Long> ranking = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("ranking")) ranking.add(e.getAsLong());
        // the name index is not stored (names are only needed by write paths, which refuse to run on a stale snapshot)
        return Optional.of(new ClanSnapshot(Map.copyOf(players), Map.copyOf(clans), Map.copyOf(byName), List.copyOf(ranking),
                o.get("lastSeq").getAsLong(), o.get("builtAtMs").getAsLong(), true));
    }

    private static ClanView clanFromJson(JsonObject j) {
        List<MissionView> missions = new ArrayList<>();
        for (JsonElement e : j.getAsJsonArray("missions")) {
            JsonObject m = e.getAsJsonObject();
            missions.add(new MissionView(m.get("slot").getAsInt(), MissionType.valueOf(m.get("type").getAsString()),
                    m.get("target").getAsLong(), m.get("progress").getAsLong(), m.get("ppu").getAsInt()));
        }
        List<UUID> members = new ArrayList<>();
        for (JsonElement e : j.getAsJsonArray("members")) members.add(UUID.fromString(e.getAsString()));
        return new ClanView(j.get("id").getAsLong(), j.get("name").getAsString(), tagFromJson(j.getAsJsonObject("tag")),
                ClanState.valueOf(j.get("state").getAsString()), j.get("level").getAsInt(), j.get("xp").getAsLong(),
                j.get("maxSlots").getAsInt(), j.get("memberCount").getAsInt(), j.get("bankDep").getAsLong(), j.get("bankPrize").getAsLong(),
                UUID.fromString(j.get("leaderUuid").getAsString()), j.get("leaderName").getAsString(),
                Recruiting.valueOf(j.get("recruiting").getAsString()), j.get("motto").getAsString(), j.get("streak").getAsInt(),
                Division.valueOf(j.get("division").getAsString()), j.get("rankPos").getAsInt(), j.get("nextTax").getAsLong(),
                List.copyOf(missions), List.copyOf(members), j.get("version").getAsLong(),
                memberViews(j), j.has("score") ? j.get("score").getAsDouble() : 0.0,
                j.has("dissolveRequestedAt") ? j.get("dissolveRequestedAt").getAsLong() : 0L,
                j.has("unpaidWeeks") ? j.get("unpaidWeeks").getAsInt() : 0, tagSpecFromJson(j),
                s(j, "weeklyEffect"), j.has("weeklyEffectUntil") ? j.get("weeklyEffectUntil").getAsLong() : 0L);
    }

    private static TagSpec tagSpecFromJson(JsonObject j) {
        if (!j.has("tagSpec") || !j.get("tagSpec").isJsonObject()) return null;
        JsonObject t = j.getAsJsonObject("tagSpec");
        return new TagSpec(s(t, "text"), s(t, "emoji"), s(t, "bracket"), s(t, "color"), s(t, "effect"), s(t, "nameColor"));
    }

    private static String s(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }

    private static List<ClanView.MemberView> memberViews(JsonObject j) {
        List<ClanView.MemberView> out = new ArrayList<>();
        if (!j.has("memberViews")) return out;
        for (JsonElement e : j.getAsJsonArray("memberViews")) {
            JsonObject m = e.getAsJsonObject();
            out.add(new ClanView.MemberView(UUID.fromString(m.get("uuid").getAsString()), m.get("name").getAsString(),
                    ClanRole.valueOf(m.get("role").getAsString()), m.get("lastSeen").getAsLong(), m.get("weekPoints").getAsLong(),
                    m.get("eligible").getAsBoolean()));
        }
        return out;
    }

    private static TagRender tagFromJson(JsonObject j) {
        return new TagRender(j.get("chat").getAsString(), j.get("tab").getAsString(), j.get("nametag").getAsString(), j.get("plain").getAsString());
    }
}
