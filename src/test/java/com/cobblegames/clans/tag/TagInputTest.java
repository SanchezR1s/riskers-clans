package com.cobblegames.clans.tag;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What players really typed on live (10-25 log): the hint brackets, "aplicar" on the same line, Spanish colour names. */
class TagInputTest {
    private static TagInput.Parsed p(String field, String raw) { return TagInput.parse(field, raw, Map.of()); }

    @Test
    void hintBracketsAreStripped() {
        assertEquals("aqua", p("nombre-color", "<aqua>").value());
        assertEquals("star", p("emoji", "[<star>]").value());
        assertEquals("ABC", p("texto", "<abc>").value());
        assertEquals("red", p("color", "\"red\"").value());
    }

    @Test
    void trailingAplicarIsTheApplyStep() {
        TagInput.Parsed a = p("color", "aqua aplicar");
        assertEquals("aqua", a.value());
        assertTrue(a.apply());
        assertTrue(p("texto", "ROJO APLICAR").apply());
        assertEquals("ROJO", p("texto", "ROJO APLICAR").value());
        assertFalse(p("color", "red").apply());
        TagInput.Parsed only = p("emoji", "aplicar");
        assertEquals("", only.value());
        assertTrue(only.apply());
    }

    @Test
    void spanishNamesAndSpacesMapToIds() {
        assertEquals("red", p("color", "Rojo").value());
        assertEquals("gold", p("color", "dorado").value());
        assertEquals("orange", p("color", "naranja").value());
        assertEquals("gold", p("nombre-color", "naranja").value(), "no orange among the 16 team colours");
        assertEquals("light_purple", p("nombre-color", "light purple").value());
        assertEquals("dark_red", p("color", "dark-red").value());
        assertEquals("heart", p("emoji", "Corazón").value());
        assertEquals("none", p("borde", "ninguno").value());
        assertEquals("rainbow", p("efecto", "arcoiris").value());
    }

    @Test
    void unknownWordsPassThroughForThePolicyToReject() {
        assertEquals("aet", p("nombre-color", "aet").value());
        assertEquals("sky", p("color", "sky").value());
    }

    @Test
    void customHexKeepsHashAndCommas() {
        assertEquals("#ff0000,#00ff00", p("color", "#FF0000, #00FF00").value());
    }

    @Test
    void textoUppercasesAndDropsSpaces() {
        assertEquals("TEAMD", p("texto", "team d").value());
        assertEquals("", p("texto", "").value());
    }

    @Test
    void catalogAliasesWinOverBuiltIns() {
        assertEquals("sunset", TagInput.parse("color", "naranja", Map.of("naranja", "sunset")).value());
    }

    @Test
    void catalogParsesTheAliasesBlock() {
        String json = JsonTagCatalog.defaultJson().replaceFirst("\\{", "{\"aliases\": {\"color\": {\"Atardecer\": \"Sunset\"}, \"_c\": \"x\"},");
        JsonTagCatalog cat = JsonTagCatalog.of(json);
        assertEquals(Map.of("atardecer", "sunset"), cat.aliases("color"));
        assertEquals(Map.of(), cat.aliases("emoji"));
        assertEquals("sunset", TagInput.parse("color", "atardecer", cat.aliases("color")).value());
        assertEquals(Map.of(), JsonTagCatalog.of(JsonTagCatalog.defaultJson()).aliases("color"));
    }

    @Test
    void everyBuiltInAliasTargetExists() {
        JsonTagCatalog cat = JsonTagCatalog.of(JsonTagCatalog.defaultJson());
        Map<String, String> kinds = Map.of("color", TagPolicy.KIND_COLOR, "emoji", TagPolicy.KIND_EMOJI, "borde", TagPolicy.KIND_BRACKET, "efecto", TagPolicy.KIND_EFFECT);
        String raw = JsonTagCatalog.defaultJson().replace(" ", "");
        // disabled emojis (enabled=false) are invisible to find() but stay in the file: an alias to them is harmless
        kinds.forEach((field, kind) -> TagInput.DEFAULTS.get(field).forEach((alias, id) ->
                assertTrue(cat.find(kind, id).isPresent() || raw.contains("\"id\":\"" + id + "\""), field + " alias " + alias + " -> " + id)));
        TagInput.DEFAULTS.get("nombre-color").forEach((alias, id) ->
                assertTrue(TagColors.NAME_COLORS.containsKey(id), "nombre-color alias " + alias + " -> " + id));
    }
}
