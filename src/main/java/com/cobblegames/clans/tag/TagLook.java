package com.cobblegames.clans.tag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C4: the look knobs of tag_catalog.json (render block, effect stops, rank ladder), immutable and swapped with the catalogue. Defaults equal
 * the literals that used to live in TagRenderer / ContrastCheck / ClanNameComposer. Pure, no IO.
 * Static readers that have no catalogue at hand (TagRenderer.frozen, ContrastCheck.reasonKey, the composer) use {@link #live()}, published by
 * JsonTagCatalog on boot and on every reload swap (one volatile read).
 */
public final class TagLook {
    /** stops == null means "derived from the clan colour" (mode lighten-mid, or no recolour). */
    public record Effect(int[] stops, String mode, double lighten) {}

    public record Surface(String prefix, String suffix) {
        static final Surface NONE = new Surface("", "");
    }

    public static final String MODE_STATIC = "static", MODE_LIGHTEN_MID = "lighten-mid", MODE_PALETTE = "palette";

    private final int frozenRgb;
    private final String fallbackLeft, fallbackRight;
    private final int emojiTint, glyphMin, glyphMax, legacyMax;
    private final double minLuminance, maxLuminance, minGreyDistance;
    private final Map<String, Effect> effects;
    private final List<String> ladder;
    private final Surface chat, tab, nametag, plain;
    private final String space;

    private TagLook(int frozenRgb, String fl, String fr, int emojiTint, int glyphMin, int glyphMax, int legacyMax,
                    double minLum, double maxLum, double minGrey, Map<String, Effect> effects, List<String> ladder,
                    Surface chat, Surface tab, Surface nametag, Surface plain, String space) {
        this.frozenRgb = frozenRgb; this.fallbackLeft = fl; this.fallbackRight = fr; this.emojiTint = emojiTint;
        this.glyphMin = glyphMin; this.glyphMax = glyphMax; this.legacyMax = legacyMax;
        this.minLuminance = minLum; this.maxLuminance = maxLum; this.minGreyDistance = minGrey;
        this.effects = effects; this.ladder = ladder;
        this.chat = chat; this.tab = tab; this.nametag = nametag; this.plain = plain; this.space = space;
    }

    private static Map<String, Effect> defaultEffects() {
        Map<String, Effect> m = new LinkedHashMap<>();
        m.put("shine", new Effect(null, MODE_LIGHTEN_MID, 0.55));
        m.put("rainbow", new Effect(TagColors.rainbowStops(), MODE_STATIC, 0));
        m.put("fire", new Effect(new int[]{0xAA0000, 0xFF5555, 0xFFAA00, 0xFFFF55}, MODE_STATIC, 0));
        m.put("ice", new Effect(new int[]{0xFFFFFF, 0x55FFFF, 0x5555FF}, MODE_STATIC, 0));
        return m;
    }

    public static final List<String> DEFAULT_LADDER = List.of("aprendiz", "experto", "elite", "pro", "maestro", "leyenda", "titan");

    public static final TagLook DEFAULT = new TagLook(0x888888, "[", "]", 0xFFFFFF, 0xE600, 0xE67F, 48,
            0.10, 0.90, 48.0, Collections.unmodifiableMap(defaultEffects()), DEFAULT_LADDER,
            Surface.NONE, Surface.NONE, Surface.NONE, Surface.NONE, " ");

    private static volatile TagLook live = DEFAULT;

    public static TagLook live() { return live; }

    static void publish(TagLook l) { live = l == null ? DEFAULT : l; }

    /** Test hook. */
    public static void reset() { live = DEFAULT; }

    public int frozenRgb() { return frozenRgb; }
    public String frozenHex() { return TagColors.hex(frozenRgb); }
    public String fallbackLeft() { return fallbackLeft; }
    public String fallbackRight() { return fallbackRight; }
    public int emojiTint() { return emojiTint; }
    public int glyphMin() { return glyphMin; }
    public int glyphMax() { return glyphMax; }
    public int legacyMax() { return legacyMax; }
    public double minLuminance() { return minLuminance; }
    public double maxLuminance() { return maxLuminance; }
    public double minGreyDistance() { return minGreyDistance; }
    public Effect effect(String id) { return effects.get(id); }
    /** Rank groups lowest to highest (stable sort of rankTiers by tier, ties keep file order). */
    public List<String> ladder() { return ladder; }
    public String space() { return space; }

    /** Applies the per-surface prefix and suffix (0 chat, 1 tab, 2 nametag, 3 plain) to a non-empty value. */
    public String surface(int which, String value) {
        Surface s = switch (which) { case 0 -> chat; case 1 -> tab; case 2 -> nametag; default -> plain; };
        return s.prefix() + value + s.suffix();
    }

    // ---------------------------------------------------------------- parsing
    /** Parses the look-related parts of tag_catalog.json. @throws IllegalArgumentException with a Spanish message. */
    static TagLook parse(JsonObject root, Map<String, Integer> rankTiers) {
        int frozen = DEFAULT.frozenRgb;
        String fl = DEFAULT.fallbackLeft, fr = DEFAULT.fallbackRight;
        int tint = DEFAULT.emojiTint, gmin = DEFAULT.glyphMin, gmax = DEFAULT.glyphMax, legacy = DEFAULT.legacyMax;
        double minL = DEFAULT.minLuminance, maxL = DEFAULT.maxLuminance, minG = DEFAULT.minGreyDistance;
        Surface[] surf = {Surface.NONE, Surface.NONE, Surface.NONE, Surface.NONE};
        String space = DEFAULT.space;
        if (root.has("render")) {
            JsonObject r = obj(root.get("render"), "render");
            if (r.has("frozenColor")) frozen = hex("render.frozenColor", r.get("frozenColor"));
            if (r.has("emojiTint")) tint = hex("render.emojiTint", r.get("emojiTint"));
            if (r.has("fallbackBracket")) {
                String s = text("render.fallbackBracket", r.get("fallbackBracket"));
                int bar = s.indexOf('|');
                if (bar < 0 || s.indexOf('|', bar + 1) >= 0 || bar > 2 || s.length() - bar - 1 > 2) {
                    throw new IllegalArgumentException("render.fallbackBracket: formato izq|der, maximo 2 caracteres por lado");
                }
                fl = s.substring(0, bar);
                fr = s.substring(bar + 1);
            }
            if (r.has("glyphMin")) gmin = glyph("render.glyphMin", r.get("glyphMin"));
            if (r.has("glyphMax")) gmax = glyph("render.glyphMax", r.get("glyphMax"));
            if (gmin > gmax) throw new IllegalArgumentException("render: glyphMin no puede ser mayor que glyphMax");
            if (r.has("legacyMaxLength")) {
                legacy = integer("render.legacyMaxLength", r.get("legacyMaxLength"));
                if (legacy < 16 || legacy > 256) throw new IllegalArgumentException("render.legacyMaxLength fuera de 16..256");
            }
            if (r.has("contrast")) {
                JsonObject c = obj(r.get("contrast"), "render.contrast");
                if (c.has("minLuminance")) minL = number("render.contrast.minLuminance", c.get("minLuminance"));
                if (c.has("maxLuminance")) maxL = number("render.contrast.maxLuminance", c.get("maxLuminance"));
                if (c.has("minGreyDistance")) minG = number("render.contrast.minGreyDistance", c.get("minGreyDistance"));
                if (minL < 0 || maxL > 1 || minL >= maxL) throw new IllegalArgumentException("render.contrast: se exige 0 <= minLuminance < maxLuminance <= 1");
                if (minG < 0 || minG > 442) throw new IllegalArgumentException("render.contrast.minGreyDistance fuera de 0..442");
            }
            if (r.has("surfaces")) {
                JsonObject s = obj(r.get("surfaces"), "render.surfaces");
                String[] names = {"chat", "tab", "nametag", "plain"};
                for (int i = 0; i < 4; i++) {
                    if (!s.has(names[i])) continue;
                    JsonObject o = obj(s.get(names[i]), "render.surfaces." + names[i]);
                    surf[i] = new Surface(affix("render.surfaces." + names[i] + ".prefix", o.get("prefix")),
                            affix("render.surfaces." + names[i] + ".suffix", o.get("suffix")));
                }
                if (s.has("sp")) space = affix("render.surfaces.sp", s.get("sp"));
            }
        }
        Map<String, Effect> fx = new LinkedHashMap<>(DEFAULT.effects);
        if (root.has("effects")) {
            for (JsonElement e : root.getAsJsonArray("effects")) {
                JsonObject o = e.getAsJsonObject();
                String id = o.get("id").getAsString();
                if (!o.has("stops") && !o.has("mode") && !o.has("lighten")) continue;
                Effect base = fx.get(id);
                String mode = o.has("mode") ? text("efecto " + id + ".mode", o.get("mode")) : null;
                if (mode != null && !mode.equals(MODE_STATIC) && !mode.equals(MODE_LIGHTEN_MID) && !mode.equals(MODE_PALETTE)) {
                    throw new IllegalArgumentException("efecto " + id + ": mode = static|lighten-mid|palette");
                }
                int[] stops = base == null ? null : base.stops();
                if (o.has("stops")) {
                    JsonArray a = o.get("stops").isJsonArray() ? o.getAsJsonArray("stops") : null;
                    if (a == null || a.size() < 2 || a.size() > 7) throw new IllegalArgumentException("efecto " + id + ": stops lleva de 2 a 7 colores");
                    stops = new int[a.size()];
                    for (int i = 0; i < stops.length; i++) stops[i] = hex("efecto " + id + ".stops", a.get(i));
                    if (mode == null) mode = MODE_STATIC;
                }
                if (mode == null) mode = base == null ? MODE_STATIC : base.mode();
                double lighten = o.has("lighten") ? number("efecto " + id + ".lighten", o.get("lighten")) : base == null ? 0.55 : base.lighten();
                if (lighten < 0 || lighten > 1) throw new IllegalArgumentException("efecto " + id + ": lighten fuera de 0..1");
                if (mode.equals(MODE_LIGHTEN_MID)) stops = null;
                else if (stops == null) throw new IllegalArgumentException("efecto " + id + ": el modo " + mode + " necesita stops");
                fx.put(id, new Effect(stops, mode, lighten));
            }
        }
        // ladder: lowest to highest; stable sort by tier so the best tier always wins, ties keep file order (later = higher)
        List<String> ladder;
        if (rankTiers.isEmpty()) ladder = DEFAULT_LADDER;
        else {
            List<String> l = new ArrayList<>(rankTiers.keySet());
            l.sort((a, b) -> Integer.compare(rankTiers.get(a), rankTiers.get(b)));
            ladder = List.copyOf(l);
        }
        return new TagLook(frozen, fl, fr, tint, gmin, gmax, legacy, minL, maxL, minG, Collections.unmodifiableMap(fx), ladder,
                surf[0], surf[1], surf[2], surf[3], space);
    }

    private static JsonObject obj(JsonElement e, String who) {
        if (e == null || !e.isJsonObject()) throw new IllegalArgumentException(who + " debe ser un objeto");
        return e.getAsJsonObject();
    }

    private static String text(String who, JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(who + " debe ser texto");
        return e.getAsString();
    }

    private static int hex(String who, JsonElement e) {
        String s = text(who, e);
        if (!TagColors.HEX.matcher(s).matches()) throw new IllegalArgumentException(who + ": color invalido " + s + " (formato #RRGGBB)");
        return TagColors.parseHex(s);
    }

    private static int glyph(String who, JsonElement e) {
        String s = text(who, e).trim();
        int v;
        try { v = Integer.parseInt(s, 16); } catch (NumberFormatException ex) { throw new IllegalArgumentException(who + ": hexadecimal invalido " + s); }
        if (v < 0xE000 || v > 0xF8FF) throw new IllegalArgumentException(who + " debe estar en la zona privada E000-F8FF");
        return v;
    }

    private static int integer(String who, JsonElement e) {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(who + " debe ser un numero");
        double d = e.getAsDouble();
        if (d != Math.rint(d)) throw new IllegalArgumentException(who + " debe ser entero");
        return (int) d;
    }

    private static double number(String who, JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(who + " debe ser un numero");
        return e.getAsDouble();
    }

    private static String affix(String who, JsonElement e) {
        if (e == null) return "";
        String s = text(who, e);
        if (s.length() > 16 || s.indexOf((char) 0xA7) >= 0 || s.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(who + ": maximo 16 caracteres, sin signo de seccion ni control");
        }
        return s;
    }
}
