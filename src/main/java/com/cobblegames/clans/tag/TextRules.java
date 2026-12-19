package com.cobblegames.clans.tag;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * C5: matcher knobs of badwords.json, immutable and swapped with the lists. Defaults equal the old literals (exact match from 3 letters,
 * near-miss from 4 letters at edit distance 1, no extra confusables or characters).
 * The extra confusables apply to the BAD-WORD MATCHING skeleton only, never to the UNIQUE tag_key / name_key skeleton: changing them must not
 * re-key clans that already exist.
 */
public final class TextRules {
    public static final TextRules DEFAULT = new TextRules(3, 4, 1, Map.of(), Set.of(), Set.of());

    private final int minExact, minNear, maxEdit;
    private final Map<Integer, String> confusables;
    private final Set<Integer> tagChars, nameChars;

    private TextRules(int minExact, int minNear, int maxEdit, Map<Integer, String> confusables, Set<Integer> tagChars, Set<Integer> nameChars) {
        this.minExact = minExact; this.minNear = minNear; this.maxEdit = maxEdit;
        this.confusables = confusables; this.tagChars = tagChars; this.nameChars = nameChars;
    }

    public int minExact() { return minExact; }
    public int minNear() { return minNear; }
    public int maxEdit() { return maxEdit; }
    /** Extra confusables (code point to one ASCII letter or digit), empty by default. */
    public Map<Integer, String> confusables() { return confusables; }
    public boolean tagCharAllowed(int cp) { return tagChars.contains(cp); }
    public boolean nameCharAllowed(int cp) { return nameChars.contains(cp); }

    /** @throws IllegalArgumentException with a Spanish message. */
    static TextRules parse(JsonObject root) {
        int minExact = 3, minNear = 4, maxEdit = 1;
        Map<Integer, String> conf = new HashMap<>();
        Set<Integer> tagChars = new HashSet<>(), nameChars = new HashSet<>();
        if (root.has("matcher")) {
            if (!root.get("matcher").isJsonObject()) throw new IllegalArgumentException("matcher debe ser un objeto");
            JsonObject m = root.getAsJsonObject("matcher");
            if (m.has("minExactLength")) minExact = intIn("matcher.minExactLength", m.get("minExactLength"), 2, 32);
            if (m.has("minNearLength")) minNear = intIn("matcher.minNearLength", m.get("minNearLength"), 2, 32);
            if (m.has("maxEditDistance")) maxEdit = intIn("matcher.maxEditDistance", m.get("maxEditDistance"), 0, 2);
            if (m.has("confusables")) {
                if (!m.get("confusables").isJsonObject()) throw new IllegalArgumentException("matcher.confusables debe ser un objeto {caracter: letra}");
                for (Map.Entry<String, JsonElement> e : m.getAsJsonObject("confusables").entrySet()) {
                    String k = e.getKey();
                    if (k.isEmpty() || k.codePointCount(0, k.length()) != 1) throw new IllegalArgumentException("matcher.confusables: la clave '" + k + "' debe ser un solo caracter");
                    String v = e.getValue().isJsonPrimitive() ? e.getValue().getAsString().toUpperCase(java.util.Locale.ROOT) : "";
                    if (v.length() != 1 || !((v.charAt(0) >= 'A' && v.charAt(0) <= 'Z') || (v.charAt(0) >= '0' && v.charAt(0) <= '9'))) {
                        throw new IllegalArgumentException("matcher.confusables: el valor de '" + k + "' debe ser una letra A-Z o un digito");
                    }
                    String up = k.toUpperCase(java.util.Locale.ROOT);
                    if (up.codePointCount(0, up.length()) != 1) throw new IllegalArgumentException("matcher.confusables: la clave '" + k + "' en mayusculas no es un solo caracter");
                    conf.put(k.toUpperCase(java.util.Locale.ROOT).codePointAt(0), v);
                }
            }
            if (m.has("tagChars")) {
                addChars("matcher.tagChars", m.get("tagChars"), tagChars);
                for (int cp : Set.copyOf(tagChars)) tagChars.add(Character.toUpperCase(cp)); // tags are upper-cased before the charset check
            }
            if (m.has("nameExtraChars")) addChars("matcher.nameExtraChars", m.get("nameExtraChars"), nameChars);
        }
        return new TextRules(minExact, minNear, maxEdit, Collections.unmodifiableMap(conf), Set.copyOf(tagChars), Set.copyOf(nameChars));
    }

    private static int intIn(String who, JsonElement e, int lo, int hi) {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || e.getAsDouble() != Math.rint(e.getAsDouble())) {
            throw new IllegalArgumentException(who + " debe ser un entero");
        }
        int v = e.getAsInt();
        if (v < lo || v > hi) throw new IllegalArgumentException(who + " fuera de " + lo + ".." + hi);
        return v;
    }

    private static void addChars(String who, JsonElement e, Set<Integer> out) {
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(who + " debe ser texto");
        String s = e.getAsString();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (cp == '<' || cp == '>' || cp == '&' || cp == 0xA7 || Character.isWhitespace(cp) || type == Character.CONTROL
                    || type == Character.FORMAT || type == Character.PRIVATE_USE || type == Character.SURROGATE || type == Character.UNASSIGNED) {
                throw new IllegalArgumentException(who + ": caracter no permitido U+" + String.format("%04X", cp) + " (nada de < > & signo de seccion, espacios ni invisibles)");
            }
            out.add(cp);
        }
    }
}
