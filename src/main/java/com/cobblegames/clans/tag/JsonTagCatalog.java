package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ConfigManager;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * tag_catalog.json, hot reloadable (two-phase ReloadParticipant). Items carry minLevel and minTier.
 * <p>Item.display per kind: colour = "#RRGGBB" or "#RRGGBB,#RRGGBB[,#RRGGBB]" (gradient); bracket = "left|right"; emoji = the single PUA glyph;
 * effect = "static:id" or "animated:id"; custom = "" (only the unlock thresholds matter).
 * Disabled entries (enabled=false) are invisible: find() does not return them, so a selection of a disabled emoji degrades away.
 */
public final class JsonTagCatalog implements TagCatalog {
    public static final String FILE = "tag_catalog.json";
    public static final String RESOURCE = "/riskers_clans/tag_catalog.default.json";
    private static final Pattern ID = Pattern.compile("^[a-z0-9_]{1,24}$");
    private static final java.util.regex.Pattern CATEGORY = Pattern.compile("^[a-z0-9_]{1,24}$");

    /** Immutable parsed catalogue. */
    record State(Map<String, Map<String, Item>> byKind, Map<String, Integer> rankTiers, TagLook look, Map<String, Map<String, String>> aliases) {
        static final State EMPTY = new State(Map.of(), Map.of(), TagLook.DEFAULT, Map.of());
    }

    private volatile State state = State.EMPTY;

    public JsonTagCatalog() {}

    /** Test and boot helper: parse a JSON string into a ready catalogue. */
    public static JsonTagCatalog of(String json) {
        JsonTagCatalog c = new JsonTagCatalog();
        c.state = parse(json);
        return c;
    }

    @Override
    public TagLook look() { return state.look(); }

    /** Makes this catalogue's look the one static readers use (boot and reload swap do it; tests call it explicitly). */
    public JsonTagCatalog publish() {
        TagLook.publish(state.look());
        return this;
    }

    // ---------------------------------------------------------------- TagCatalog
    @Override
    public Optional<Item> find(String kind, String id) {
        Map<String, Item> m = state.byKind().get(kind);
        return m == null || id == null ? Optional.empty() : Optional.ofNullable(m.get(id));
    }

    @Override
    public Map<String, String> aliases(String field) {
        return state.aliases().getOrDefault(field, Map.of());
    }

    @Override
    public List<Item> all(String kind) {
        Map<String, Item> m = state.byKind().get(kind);
        return m == null ? List.of() : List.copyOf(m.values());
    }

    /** Unknown or empty rank group means "no paid rank": tier 1. */
    @Override
    public int tierOfRank(String rankGroup) {
        if (rankGroup == null || rankGroup.isEmpty()) return 1;
        return state.rankTiers().getOrDefault(rankGroup.toLowerCase(Locale.ROOT), 1);
    }

    // ---------------------------------------------------------------- reload
    @Override
    public String name() { return FILE; }

    @Override
    public Runnable prepare(Path configDir) throws Exception {
        String json = Files.readString(configDir.resolve(FILE), StandardCharsets.UTF_8);
        State fresh = parse(json);
        return () -> { this.state = fresh; TagLook.publish(fresh.look()); };
    }

    /**
     * Boot (DB thread): writes the default file when missing (raw text, so the backslash-u escapes survive), then parses it.
     * A broken file falls back to the embedded default so the node still renders; the problem is logged.
     */
    public void loadInitial(ConfigManager cfg) {
        Path f = cfg.dir().resolve(FILE);
        try {
            if (!Files.exists(f)) {
                Files.createDirectories(cfg.dir());
                ConfigManager.writeAtomic(f, defaultJson());
            }
            this.state = parse(Files.readString(f, StandardCharsets.UTF_8));
        } catch (Exception e) {
            ClansMod.LOGGER.error("[RiskersClans] {} invalido, usando el catalogo embebido: {}", FILE, e.getMessage());
            this.state = parse(defaultJson());
        }
        TagLook.publish(state.look());
    }

    public static String defaultJson() {
        try (InputStream in = JsonTagCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("falta el recurso " + RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- parsing
    /** @throws IllegalArgumentException with a Spanish message naming the offending entry. */
    static State parse(String json) {
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) throw new IllegalArgumentException("la raiz debe ser un objeto");
            root = el.getAsJsonObject();
        } catch (com.google.gson.JsonParseException e) {
            throw new IllegalArgumentException("JSON invalido: " + e.getMessage());
        }
        Map<String, Integer> ranks = new LinkedHashMap<>();
        if (root.has("rankTiers")) {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("rankTiers").entrySet()) {
                int t = e.getValue().getAsInt();
                if (t < 0 || t > TagPolicy.MAX_TIER) throw new IllegalArgumentException("rankTiers." + e.getKey() + " fuera de 0..5");
                ranks.put(e.getKey().toLowerCase(Locale.ROOT), t);
            }
        }
        TagLook look = TagLook.parse(root, ranks);
        final int GLYPH_MIN = look.glyphMin(), GLYPH_MAX = look.glyphMax();
        Map<String, Map<String, Item>> kinds = new LinkedHashMap<>();
        for (String k : List.of(TagPolicy.KIND_COLOR, TagPolicy.KIND_BRACKET, TagPolicy.KIND_EMOJI, TagPolicy.KIND_EFFECT, TagPolicy.KIND_CUSTOM)) {
            kinds.put(k, new LinkedHashMap<>());
        }

        for (JsonObject o : objects(root, "colors")) {
            String id = id(o);
            int[] stops;
            if (o.has("gradient")) {
                JsonArray g = o.getAsJsonArray("gradient");
                if (g.size() < 2 || g.size() > 3) throw new IllegalArgumentException("color " + id + ": el degradado lleva 2 o 3 colores");
                stops = new int[g.size()];
                for (int i = 0; i < stops.length; i++) stops[i] = hex(id, g.get(i).getAsString());
            } else {
                stops = new int[]{hex(id, str(o, "hex", id))};
            }
            put(kinds, TagPolicy.KIND_COLOR, new Item(id, TagPolicy.KIND_COLOR, level(o, id), tier(o, id), TagColors.join(stops)), o);
        }
        for (JsonObject o : objects(root, "brackets")) {
            String id = id(o);
            String l = o.has("left") ? o.get("left").getAsString() : "";
            String r = o.has("right") ? o.get("right").getAsString() : "";
            if (l.indexOf('|') >= 0 || r.indexOf('|') >= 0 || l.length() > 2 || r.length() > 2) {
                throw new IllegalArgumentException("corchete " + id + ": maximo 2 caracteres por lado y sin '|'");
            }
            put(kinds, TagPolicy.KIND_BRACKET, new Item(id, TagPolicy.KIND_BRACKET, level(o, id), tier(o, id), l + "|" + r), o);
        }
        for (JsonObject o : objects(root, "emojis")) {
            String id = id(o);
            String glyph = str(o, "glyph", id);
            if (glyph.codePointCount(0, glyph.length()) != 1 || glyph.codePointAt(0) < GLYPH_MIN || glyph.codePointAt(0) > GLYPH_MAX) {
                throw new IllegalArgumentException("emoji " + id + ": el glifo debe ser un unico caracter " + String.format("%04X-%04X", GLYPH_MIN, GLYPH_MAX));
            }
            if (enabled(o)) put(kinds, TagPolicy.KIND_EMOJI, new Item(id, TagPolicy.KIND_EMOJI, level(o, id), tier(o, id), glyph), o);
        }
        for (JsonObject o : objects(root, "effects")) {
            String id = id(o);
            String type = o.has("type") ? o.get("type").getAsString() : "static";
            if (!type.equals("static") && !type.equals("animated")) throw new IllegalArgumentException("efecto " + id + ": type = static|animated");
            if (enabled(o)) put(kinds, TagPolicy.KIND_EFFECT, new Item(id, TagPolicy.KIND_EFFECT, level(o, id), tier(o, id), type + ":" + id), o);
        }
        if (root.has("custom")) {
            JsonObject c = root.getAsJsonObject("custom");
            for (String id : List.of("solid", "gradient2", "gradient3")) {
                if (!c.has(id)) continue;
                JsonObject o = c.getAsJsonObject(id);
                put(kinds, TagPolicy.KIND_CUSTOM, new Item(id, TagPolicy.KIND_CUSTOM, level(o, id), tier(o, id), ""), o);
            }
        }

        if (!kinds.get(TagPolicy.KIND_COLOR).containsKey(TagPolicy.DEFAULT_COLOR)) {
            throw new IllegalArgumentException("falta el color por defecto '" + TagPolicy.DEFAULT_COLOR + "'");
        }
        if (!kinds.get(TagPolicy.KIND_BRACKET).containsKey(TagPolicy.DEFAULT_BRACKET)) {
            throw new IllegalArgumentException("falta el corchete por defecto '" + TagPolicy.DEFAULT_BRACKET + "'");
        }
        Map<String, Map<String, Item>> frozen = new LinkedHashMap<>();
        kinds.forEach((k, v) -> frozen.put(k, Collections.unmodifiableMap(v)));
        return new State(Collections.unmodifiableMap(frozen), Map.copyOf(ranks), look, aliases(root));
    }

    /** Optional {"aliases": {"color": {"rojo": "red"}, "emoji": {...}}}: keys folded to lowercase without accents, values = catalogue ids. */
    private static Map<String, Map<String, String>> aliases(JsonObject root) {
        if (!root.has("aliases") || !root.get("aliases").isJsonObject()) return Map.of();
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> f : root.getAsJsonObject("aliases").entrySet()) {
            if (f.getKey().startsWith("_") || !f.getValue().isJsonObject()) continue;
            Map<String, String> m = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : f.getValue().getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonPrimitive()) throw new IllegalArgumentException("aliases." + f.getKey() + "." + e.getKey() + " debe ser un texto");
                m.put(TagInput.fold(e.getKey().trim()).replace(' ', '_'), e.getValue().getAsString().trim().toLowerCase(Locale.ROOT));
            }
            out.put(f.getKey(), Map.copyOf(m));
        }
        return Map.copyOf(out);
    }

    private static List<JsonObject> objects(JsonObject root, String key) {
        List<JsonObject> out = new ArrayList<>();
        if (!root.has(key)) return out;
        for (JsonElement e : root.getAsJsonArray(key)) out.add(e.getAsJsonObject());
        return out;
    }

    private static String id(JsonObject o) {
        String id = str(o, "id", "?");
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("id invalido: " + id + " (a-z, 0-9, _)");
        return id;
    }

    private static String str(JsonObject o, String key, String who) {
        if (!o.has(key)) throw new IllegalArgumentException(who + ": falta '" + key + "'");
        return o.get(key).getAsString();
    }

    private static int hex(String who, String s) {
        if (!TagColors.HEX.matcher(s).matches()) throw new IllegalArgumentException(who + ": color invalido " + s);
        return TagColors.parseHex(s);
    }

    private static int level(JsonObject o, String id) {
        int v = o.has("minLevel") ? o.get("minLevel").getAsInt() : 1;
        if (v < 1 || v > 5) throw new IllegalArgumentException(id + ": minLevel fuera de 1..5");
        return v;
    }

    private static int tier(JsonObject o, String id) {
        int v = o.has("minTier") ? o.get("minTier").getAsInt() : 0;
        if (v < 0 || v > TagPolicy.MAX_TIER) throw new IllegalArgumentException(id + ": minTier fuera de 0..5");
        return v;
    }

    private static boolean enabled(JsonObject o) { return !o.has("enabled") || o.get("enabled").getAsBoolean(); }

    private static void put(Map<String, Map<String, Item>> kinds, String kind, Item item, JsonObject o) {
        item = item.withMeta(meta(o, "name", 40, item.id()), meta(o, "lore", 160, item.id()), category(o, item.id()));
        put(kinds, kind, item);
    }

    private static String meta(JsonObject o, String key, int max, String id) {
        if (!o.has(key)) return "";
        if (!o.get(key).isJsonPrimitive() || !o.get(key).getAsJsonPrimitive().isString()) throw new IllegalArgumentException(id + ": " + key + " debe ser texto");
        String v = o.get(key).getAsString().trim();
        if (v.length() > max || v.indexOf((char) 0xA7) >= 0 || v.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(id + ": " + key + " maximo " + max + " caracteres, sin signo de seccion ni control");
        }
        return v;
    }

    private static String category(JsonObject o, String id) {
        String v = meta(o, "category", 24, id);
        if (!v.isEmpty() && !CATEGORY.matcher(v).matches()) throw new IllegalArgumentException(id + ": category = a-z, 0-9, _ (maximo 24)");
        return v;
    }

    private static void put(Map<String, Map<String, Item>> kinds, String kind, Item item) {
        if (kinds.get(kind).put(item.id(), item) != null) throw new IllegalArgumentException("id duplicado en " + kind + ": " + item.id());
    }
}
