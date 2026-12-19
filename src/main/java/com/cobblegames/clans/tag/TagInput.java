package com.cobblegames.clans.tag;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Cleans what a player typed after {@code /clan tag <campo>} (owner 10-26: players copy the hints literally).
 * Strips {@code < > [ ] { } " ' `}, accepts a trailing "aplicar" in the same command, turns "light purple" into light_purple
 * and maps Spanish names (rojo, azul, estrella ...) to catalogue ids through {@link #DEFAULTS} plus the optional
 * {@code "aliases"} block of tag_catalog.json (hot reload). Pure and static.
 */
public final class TagInput {
    private TagInput() {}

    /** field = texto | color | emoji | borde | efecto | nombre-color; value = cleaned id or text; apply = "aplicar" was appended. */
    public record Parsed(String field, String value, boolean apply) {}

    /** Built-in aliases per editor field (accent-free, lowercase keys). tag_catalog.json "aliases" adds to / overrides them. */
    public static final Map<String, Map<String, String>> DEFAULTS = new LinkedHashMap<>();
    static {
        Map<String, String> base = new LinkedHashMap<>();
        put(base, "red", "rojo", "roja");
        put(base, "dark_red", "rojo_oscuro", "granate", "vino");
        put(base, "gold", "dorado", "dorada", "oro");
        put(base, "yellow", "amarillo", "amarilla");
        put(base, "green", "verde", "verde_claro");
        put(base, "dark_green", "verde_oscuro");
        put(base, "aqua", "celeste", "cian", "cyan", "turquesa", "aguamarina");
        put(base, "dark_aqua", "cian_oscuro", "turquesa_oscuro");
        put(base, "blue", "azul");
        put(base, "dark_blue", "azul_oscuro", "marino");
        put(base, "light_purple", "morado", "morada", "lila", "violeta", "magenta", "fucsia", "purple", "purpura");
        put(base, "dark_purple", "morado_oscuro", "purpura_oscuro");
        put(base, "white", "blanco", "blanca");
        put(base, "gray", "gris", "grey");
        put(base, "dark_gray", "gris_oscuro", "dark_grey");
        put(base, "black", "negro", "negra");
        Map<String, String> color = new LinkedHashMap<>(base);
        // the tag catalogue has no black / grays / dark_blue (unreadable in chat): those names only colour the player name
        color.values().removeIf(id -> id.equals("black") || id.equals("gray") || id.equals("dark_gray") || id.equals("dark_blue"));
        put(color, "orange", "naranja", "anaranjado");
        put(color, "pink", "rosa", "rosado", "rosada");
        put(color, "lime", "lima", "verde_lima");
        put(color, "sky", "cielo", "azul_cielo");
        Map<String, String> name = new LinkedHashMap<>(base);
        put(name, "gold", "naranja", "orange");
        put(name, "light_purple", "rosa", "rosado", "pink");
        put(name, "green", "lima", "lime");
        put(name, "aqua", "cielo", "sky");
        Map<String, String> emoji = new LinkedHashMap<>();
        put(emoji, "star", "estrella");
        put(emoji, "heart", "corazon");
        put(emoji, "bolt", "rayo");
        put(emoji, "leaf", "hoja");
        put(emoji, "drop", "gota");
        put(emoji, "flame", "llama", "fuego");
        put(emoji, "paw", "huella", "pata");
        put(emoji, "snow", "nieve", "copo");
        put(emoji, "shield", "escudo");
        put(emoji, "sword", "espada");
        put(emoji, "clover", "trebol");
        put(emoji, "crown", "corona");
        put(emoji, "diamond", "diamante");
        put(emoji, "comet", "cometa");
        Map<String, String> bracket = new LinkedHashMap<>();
        put(bracket, "square", "cuadrado", "corchetes");
        put(bracket, "round", "redondo", "parentesis");
        put(bracket, "angle", "angulo", "flechas");
        put(bracket, "dots", "puntos");
        put(bracket, "guil", "comillas");
        put(bracket, "none", "ninguno", "sin", "nada");
        Map<String, String> effect = new LinkedHashMap<>();
        put(effect, "shine", "brillo");
        put(effect, "pulse", "pulso");
        put(effect, "rainbow", "arcoiris");
        put(effect, "fire", "fuego");
        put(effect, "ice", "hielo");
        DEFAULTS.put("color", Map.copyOf(color));
        DEFAULTS.put("nombre-color", Map.copyOf(name));
        DEFAULTS.put("emoji", Map.copyOf(emoji));
        DEFAULTS.put("borde", Map.copyOf(bracket));
        DEFAULTS.put("efecto", Map.copyOf(effect));
    }

    private static void put(Map<String, String> m, String id, String... aliases) {
        for (String a : aliases) m.put(a, id);
    }

    private static final String STRIP = "<>[]{}\"'`";

    /**
     * @param field   the editor field the command was typed for
     * @param raw     what follows the field name (may be empty: clears the field)
     * @param aliases catalogue aliases for this field (may be empty), applied before {@link #DEFAULTS}
     */
    public static Parsed parse(String field, String raw, Map<String, String> aliases) {
        StringBuilder sb = new StringBuilder();
        String in = raw == null ? "" : raw;
        for (int i = 0; i < in.length(); i++) {
            char ch = in.charAt(i);
            sb.append(STRIP.indexOf(ch) >= 0 ? ' ' : ch);
        }
        String v = sb.toString().trim().replaceAll("\\s+", " ");
        boolean apply = false;
        String lower = v.toLowerCase(Locale.ROOT);
        if (lower.equals("aplicar")) {
            v = "";
            apply = true;
        } else if (lower.endsWith(" aplicar")) {
            v = v.substring(0, v.length() - " aplicar".length()).trim();
            apply = true;
        }
        if (field.equals("texto")) return new Parsed(field, v.replace(" ", "").toUpperCase(Locale.ROOT), apply);
        if (v.startsWith("#")) return new Parsed(field, v.replace(" ", "").toLowerCase(Locale.ROOT), apply);
        String id = fold(v).replace(' ', '_').replace('-', '_');
        String mapped = aliases == null ? null : aliases.get(id);
        if (mapped == null) mapped = DEFAULTS.getOrDefault(field, Map.of()).get(id);
        return new Parsed(field, mapped != null ? mapped : id, apply);
    }

    /** Lowercase without accents (dorado, Corazón -> corazon). */
    static String fold(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.toLowerCase(Locale.ROOT);
    }
}
