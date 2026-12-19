package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.ReloadParticipant;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * badwords.json (hot reloadable): bad words, innocent fragments, reserved tags and reserved names. Registered in the ServiceRegistry under
 * this class so membership/bank (clan creation and rename) run the SAME pipeline as the tag service:
 * {@code services.require(TagLists.class).clanName(raw, staff)}.
 */
public final class TagLists implements ReloadParticipant {
    public static final String FILE = "badwords.json";
    public static final String RESOURCE = "/riskers_clans/badwords.default.json";
    /** Result detail of a near-miss tag; the message is error.bad_word.near_badword in membership_es.json. */
    public static final String NEAR_BADWORD = "near_badword";

    private record State(List<String> badwords, List<String> allow, Set<String> reservedTags, Set<String> reservedNames, TextRules rules) {
        static final State EMPTY = new State(List.of(), List.of(), Set.of(), Set.of(), TextRules.DEFAULT);
    }

    private volatile State state = State.EMPTY;

    public static TagLists of(String json) {
        TagLists l = new TagLists();
        l.state = parse(json);
        return l;
    }

    // ---------------------------------------------------------------- pipeline entry points
    /** Staff may bypass the reserved words (never the bad words). */
    public Result<TagSanitizer.Sanitized> tag(String raw, boolean staff) {
        State s = state;
        Result<TagSanitizer.Sanitized> r = TagSanitizer.tag(raw, staff ? Set.of() : s.reservedTags(), s.badwords(), s.allow(), s.rules());
        // Owner ruling 10-24 (round 4): a tag one edit away from a bad word is REFUSED (creation and change), not parked as PENDING.
        if (!staff && r instanceof Result.Ok<TagSanitizer.Sanitized> ok && TagSanitizer.nearBadword(TagSanitizer.matchSkeleton(ok.value().value(), ok.value().skeleton(), s.rules()), s.badwords(), s.rules())) {
            return Result.err(ErrorCode.BAD_WORD, NEAR_BADWORD);
        }
        return r;
    }

    public Result<TagSanitizer.Sanitized> clanName(String raw, boolean staff) {
        State s = state;
        return TagSanitizer.clanName(raw, staff ? Set.of() : s.reservedNames(), s.badwords(), s.allow(), s.rules());
    }

    /** True when the tag skeleton is within one edit of a bad word: {@link #tag} refuses it for non-staff (no PENDING state any more). */
    public boolean nearBadword(String skeleton) { return TagSanitizer.nearBadword(skeleton, state.badwords(), state.rules()); }

    public TextRules rules() { return state.rules(); }

    public List<String> badwords() { return state.badwords(); }

    public Set<String> reservedTags() { return state.reservedTags(); }

    public Set<String> reservedNames() { return state.reservedNames(); }

    // ---------------------------------------------------------------- reload
    @Override
    public String name() { return FILE; }

    @Override
    public Runnable prepare(Path configDir) throws Exception {
        State fresh = parse(Files.readString(configDir.resolve(FILE), StandardCharsets.UTF_8));
        return () -> this.state = fresh;
    }

    public void loadInitial(ConfigManager cfg) {
        Path f = cfg.dir().resolve(FILE);
        try {
            if (!Files.exists(f)) {
                Files.createDirectories(cfg.dir());
                ConfigManager.writeAtomic(f, defaultJson());
            }
            this.state = parse(Files.readString(f, StandardCharsets.UTF_8));
        } catch (Exception e) {
            ClansMod.LOGGER.error("[RiskersClans] {} invalido, usando la lista embebida: {}", FILE, e.getMessage());
            this.state = parse(defaultJson());
        }
    }

    public static String defaultJson() {
        try (InputStream in = TagLists.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("falta el recurso " + RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static State parse(String json) {
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) throw new IllegalArgumentException("la raiz debe ser un objeto");
            root = el.getAsJsonObject();
        } catch (com.google.gson.JsonParseException e) {
            throw new IllegalArgumentException("JSON invalido: " + e.getMessage());
        }
        return new State(list(root, "badwords"), list(root, "allow"),
                new LinkedHashSet<>(list(root, "reservedTags")), new LinkedHashSet<>(list(root, "reservedNames")), TextRules.parse(root));
    }

    private static List<String> list(JsonObject root, String key) {
        List<String> out = new ArrayList<>();
        if (!root.has(key)) return List.of();
        JsonArray a = root.getAsJsonArray(key);
        for (JsonElement e : a) {
            String s = e.getAsString().trim();
            if (!s.isEmpty()) out.add(s);
        }
        return List.copyOf(out);
    }
}
