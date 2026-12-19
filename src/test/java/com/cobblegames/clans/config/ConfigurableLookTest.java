package com.cobblegames.clans.config;

import com.cobblegames.clans.compose.ClanNameComposer;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.tag.ContrastCheck;
import com.cobblegames.clans.tag.JsonTagCatalog;
import com.cobblegames.clans.tag.RankLadder;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagLists;
import com.cobblegames.clans.tag.TagLook;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagRenderer;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.tag.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** C4 (tag_catalog.json look block, effect stops, item texts, rank ladder) and C5 (badwords.json matcher) without a server. */
class ConfigurableLookTest {
    @TempDir Path dir;

    @AfterEach
    void reset() { TagLook.reset(); }

    private static String catalogJson(Consumer<JsonObject> edit) {
        JsonObject o = JsonParser.parseString(JsonTagCatalog.defaultJson()).getAsJsonObject();
        edit.accept(o);
        return o.toString();
    }

    private static JsonObject render(JsonObject o) {
        if (!o.has("render")) o.add("render", new JsonObject());
        return o.getAsJsonObject("render");
    }

    private static TagSpec spec(String color, String effect, String emoji) {
        return new TagSpec("RKS", emoji, "square", color, effect, "");
    }

    private ConfigManager manager() throws IOException {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        return cm;
    }

    // ------------------------------------------------------------------------------------------ C4 defaults

    @Test
    void shippedDefaultLooksLikeTheOldLiterals() {
        TagLook l = JsonTagCatalog.of(JsonTagCatalog.defaultJson()).look();
        assertEquals(0x888888, l.frozenRgb());
        assertEquals("[", l.fallbackLeft());
        assertEquals(0xFFFFFF, l.emojiTint());
        assertEquals(0xE600, l.glyphMin());
        assertEquals(0xE67F, l.glyphMax());
        assertEquals(48, l.legacyMax());
        assertEquals(0.10, l.minLuminance());
        assertEquals(0.90, l.maxLuminance());
        assertEquals(48.0, l.minGreyDistance());
        assertEquals(TagLook.DEFAULT_LADDER, l.ladder());
        assertEquals(TagLook.DEFAULT.legacyMax(), TagLook.live().legacyMax());
        // a file with no render block at all behaves the same
        TagLook bare = JsonTagCatalog.of(catalogJson(o -> o.remove("render"))).look();
        assertEquals(l.frozenRgb(), bare.frozenRgb());
        assertArrayEquals(l.effect("fire").stops(), bare.effect("fire").stops());
        assertEquals(l.effect("shine").lighten(), bare.effect("shine").lighten());
    }

    // ------------------------------------------------------------------------------------------ frozen grey

    @Test
    void frozenColourFollowsTheCatalogueEverywhere() {
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> render(o).addProperty("frozenColor", "#7799cc"))).publish();
        TagRender frozen = TagRenderer.render(spec("red", "", ""), 5, ClanState.FROZEN, cat);
        assertEquals("<#7799cc>[RKS]</#7799cc>", frozen.chat());
        assertEquals("&#7799CC[RKS]", frozen.tab());
        TagRender stored = TagRenderer.render(spec("red", "", ""), 5, ClanState.ACTIVE, cat);
        assertEquals("<#7799cc>[RKS]</#7799cc>", TagRenderer.frozen(stored).chat());      // static reader uses the published look
        assertEquals("<#7799cc>[CLAN]</#7799cc>", TagRenderer.grey("CLAN", "square", cat).chat());
        // the contrast check keeps colours away from the NEW grey, not the old one
        assertEquals("", ContrastCheck.reasonKey(0x888888, cat.look()));
        assertTrue(ContrastCheck.reasonKey(0x7799cc, cat.look()).startsWith("contrast_frozen:"));
        assertTrue(ContrastCheck.reasonKey(0x7799cc).startsWith("contrast_frozen:"));
    }

    @Test
    void contrastLimitsAndLegacyLengthAreConfigurable() {
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> {
            JsonObject r = render(o);
            JsonObject c = new JsonObject();
            c.addProperty("minLuminance", 0.30);
            c.addProperty("maxLuminance", 0.60);
            c.addProperty("minGreyDistance", 10);
            r.add("contrast", c);
            r.addProperty("legacyMaxLength", 20);
        }));
        assertTrue(ContrastCheck.reasonKey(0x202020, cat.look()).startsWith("contrast_dark:"));
        assertTrue(ContrastCheck.reasonKey(0xF0F0F0, cat.look()).startsWith("contrast_light:"));
        TagRender r = TagRenderer.render(new TagSpec("ABCDE", "", "square", "aurora", "", ""), 5, ClanState.ACTIVE, cat);
        assertTrue(r.tab().length() <= 20, r.tab());
    }

    // ------------------------------------------------------------------------------------------ effects

    @Test
    void effectStopsAndLightenComeFromTheFile() {
        String json = catalogJson(o -> {
            for (var e : o.getAsJsonArray("effects")) {
                JsonObject fx = e.getAsJsonObject();
                if (fx.get("id").getAsString().equals("fire")) {
                    JsonArray st = new JsonArray();
                    st.add("#112233"); st.add("#7799cc");
                    fx.add("stops", st);
                }
                if (fx.get("id").getAsString().equals("shine")) fx.addProperty("lighten", 0.0);
            }
        });
        JsonTagCatalog cat = JsonTagCatalog.of(json);
        // fire is disabled in the shipped catalogue; enabled ones render with the file values
        assertArrayEquals(new int[]{0x112233, 0x7799cc}, cat.look().effect("fire").stops());
        TagRender plainShine = TagRenderer.render(spec("red", "shine", ""), 5, ClanState.ACTIVE, cat);
        TagRender defaultShine = TagRenderer.render(spec("red", "shine", ""), 5, ClanState.ACTIVE, JsonTagCatalog.of(JsonTagCatalog.defaultJson()));
        assertNotEquals(defaultShine.chat(), plainShine.chat(), "lighten 0 changes the middle stop");
        assertEquals("<gradient:#ff5555:#ff5555:#ff5555>[RKS]</gradient>", plainShine.chat());
    }

    @Test
    void aNewEffectIdWithStopsNeedsNoJar() {
        String json = catalogJson(o -> {
            JsonObject fx = new JsonObject();
            fx.addProperty("id", "sunset");
            fx.addProperty("type", "static");
            fx.addProperty("minLevel", 1);
            fx.addProperty("minTier", 0);
            JsonArray st = new JsonArray();
            st.add("#ff0000"); st.add("#00ff00"); st.add("#0000ff");
            fx.add("stops", st);
            o.getAsJsonArray("effects").add(fx);
        });
        JsonTagCatalog cat = JsonTagCatalog.of(json);
        TagRender r = TagRenderer.render(spec("red", "sunset", ""), 5, ClanState.ACTIVE, cat);
        assertEquals("<gradient:#ff0000:#00ff00:#0000ff>[RKS]</gradient>", r.chat());
    }

    @Test
    void invalidEffectStopsAreRejected() {
        for (String bad : new String[]{"[\"#ff0000\"]", "[\"#ff0000\",\"zzz\"]", "[\"#111111\",\"#222222\",\"#333333\",\"#444444\",\"#555555\",\"#666666\",\"#777777\",\"#888888\"]"}) {
            String json = catalogJson(o -> {
                JsonObject fx = o.getAsJsonArray("effects").get(0).getAsJsonObject();
                fx.add("stops", JsonParser.parseString(bad));
            });
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(json), bad);
            assertTrue(e.getMessage().contains("efecto shine"), e.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> o.getAsJsonArray("effects").get(0).getAsJsonObject().addProperty("mode", "raro"))));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> o.getAsJsonArray("effects").get(0).getAsJsonObject().addProperty("lighten", 2))));
    }

    // ------------------------------------------------------------------------------------------ emoji / glyph / surfaces

    @Test
    void emojiTintGlyphRangeAndComposerAgree() {
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> render(o).addProperty("emojiTint", "#ff00ff"))).publish();
        String emoji = cat.all(TagPolicy.KIND_EMOJI).get(0).id();
        TagRender r = TagRenderer.render(spec("red", "", emoji), 5, ClanState.ACTIVE, cat);
        assertTrue(r.chat().startsWith("<#ff00ff>"), r.chat());
        assertTrue(r.tab().startsWith("&#FF00FF"), r.tab());
        // the composer recognises the new wrapper and drops the emoji first when the nickname is too long
        ClanNameComposer.Result c = ClanNameComposer.compose(new ClanNameComposer.Input("Jugador", r, null, 12));
        assertTrue(c.droppedEmoji(), c.miniMessage());
        // glyph range: an emoji outside the range is rejected, inside accepted
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> {
            render(o).addProperty("glyphMin", "E6F0");
            render(o).addProperty("glyphMax", "E6FF");
        })));
        assertNotNull(JsonTagCatalog.of(catalogJson(o -> {
            render(o).addProperty("glyphMin", "E000");
            render(o).addProperty("glyphMax", "F8FF");
        })));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> {
            render(o).addProperty("glyphMin", "E700");
            render(o).addProperty("glyphMax", "E600");
        })));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> render(o).addProperty("glyphMin", "0041"))));
    }

    @Test
    void fallbackBracketAndSurfaces() {
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> {
            JsonObject r = render(o);
            r.addProperty("fallbackBracket", "<|>".replace('<', '(').replace('>', ')'));
            JsonObject s = new JsonObject();
            JsonObject chat = new JsonObject();
            chat.addProperty("prefix", "[");
            chat.addProperty("suffix", "]");
            s.add("chat", chat);
            s.addProperty("sp", "  ");
            r.add("surfaces", s);
        }));
        assertEquals("(", cat.look().fallbackLeft());
        assertEquals(")", cat.look().fallbackRight());
        assertEquals("[<x>]", cat.look().surface(0, "<x>"));
        assertEquals("<x>", cat.look().surface(1, "<x>"));
        assertEquals("  ", cat.look().space());
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> render(o).addProperty("fallbackBracket", "sin barra"))));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> {
            JsonObject s = new JsonObject();
            JsonObject chat = new JsonObject();
            chat.addProperty("prefix", "a" + (char) 0xA7 + "b");
            s.add("chat", chat);
            render(o).add("surfaces", s);
        })));
    }

    // ------------------------------------------------------------------------------------------ item texts

    @Test
    void itemNameLoreCategoryHaveFallbacksAndLimits() {
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> {
            JsonObject c = o.getAsJsonArray("colors").get(0).getAsJsonObject();
            c.addProperty("name", "Blanco nieve");
            c.addProperty("lore", "El clasico");
            c.addProperty("category", "basicos");
        }));
        TagCatalog.Item named = cat.all(TagPolicy.KIND_COLOR).get(0);
        assertEquals("Blanco nieve", named.displayName());
        assertEquals("El clasico", named.lore());
        assertEquals("basicos", named.category());
        TagCatalog.Item plain = cat.all(TagPolicy.KIND_COLOR).get(1);
        assertEquals(plain.id(), plain.displayName(), "no name falls back to the id");
        assertEquals("", plain.lore());
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> o.getAsJsonArray("colors").get(0).getAsJsonObject().addProperty("category", "Mala Categoria"))));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(catalogJson(o -> o.getAsJsonArray("colors").get(0).getAsJsonObject().addProperty("name", "x".repeat(41)))));
    }

    // ------------------------------------------------------------------------------------------ rank ladder

    @Test
    void ladderDerivesFromRankTiersAndTitanStaysAboveLeyenda() {
        TagLook def = JsonTagCatalog.of(JsonTagCatalog.defaultJson()).look();
        assertEquals(List.of("aprendiz", "experto", "elite", "pro", "maestro", "leyenda", "titan"), def.ladder());
        Map<String, String> groups = Map.of("leyenda", "leyenda", "titan", "titan", "_ladder", String.join(",", def.ladder()));
        assertEquals("titan", RankLadder.pick(Set.of("leyenda", "titan"), groups, RankLadder.ladderOf(groups, List.of())).orElseThrow());
        // a new rank is appended in the file: no jar change
        JsonTagCatalog cat = JsonTagCatalog.of(catalogJson(o -> o.getAsJsonObject("rankTiers").addProperty("mitico", 5)));
        assertEquals("mitico", cat.look().ladder().get(cat.look().ladder().size() - 1));
        Map<String, String> g2 = Map.of("titan", "titan", "mitico", "mitico", "_ladder", String.join(",", cat.look().ladder()));
        assertEquals("mitico", RankLadder.pick(Set.of("titan", "mitico"), g2, RankLadder.ladderOf(g2, List.of())).orElseThrow());
        assertEquals(5, cat.tierOfRank("mitico"));
        // without the reserved key the built-in ladder still decides (old behaviour)
        assertEquals("titan", RankLadder.pick(Set.of("leyenda", "titan"), Map.of("leyenda", "leyenda", "titan", "titan"), RankLadder.ladderOf(Map.of(), TagLook.DEFAULT_LADDER)).orElseThrow());
        assertTrue(RankLadder.pick(Set.of(), g2, cat.look().ladder()).isEmpty());
    }

    // ------------------------------------------------------------------------------------------ hot reload

    @Test
    void catalogueReloadAppliesAndABadValueKeepsTheOldOne() throws Exception {
        ConfigManager cm = manager();
        JsonTagCatalog cat = new JsonTagCatalog();
        cat.loadInitial(cm);
        cm.register(cat);
        assertEquals(0x888888, cat.look().frozenRgb());
        Path file = dir.resolve(JsonTagCatalog.FILE);
        // good edit: applied by recargar
        ConfigManager.writeAtomic(file, catalogJson(o -> render(o).addProperty("frozenColor", "#123456")));
        List<String> ok = cm.reload();
        assertFalse(ConfigManager.hasErrors(ok), ok.toString());
        assertEquals(0x123456, cat.look().frozenRgb());
        assertEquals(0x123456, TagLook.live().frozenRgb(), "static readers follow the swap");
        // bad edit: Spanish problem line, old value kept
        ConfigManager.writeAtomic(file, catalogJson(o -> render(o).addProperty("frozenColor", "gris")));
        List<String> bad = cm.reload();
        assertTrue(bad.stream().anyMatch(l -> l.startsWith("ERROR tag_catalog.json") && l.contains("frozenColor")), bad.toString());
        assertEquals(0x123456, cat.look().frozenRgb());
        assertEquals(0x123456, TagLook.live().frozenRgb());
    }

    // ------------------------------------------------------------------------------------------ C5

    private static final String LISTS = "{\"badwords\":[\"puta\",\"gol\",\"ab\"],\"allow\":[],\"reservedTags\":[],\"reservedNames\":[]%s}";

    private static TagLists lists(String extra) {
        return TagLists.of(String.format(LISTS, extra));
    }

    @Test
    void matcherDefaultsGiveTheSameVerdictsAsBefore() {
        TagLists withBlock = TagLists.of(TagLists.defaultJson());
        JsonObject o = JsonParser.parseString(TagLists.defaultJson()).getAsJsonObject();
        o.remove("matcher");
        TagLists without = TagLists.of(o.toString());
        assertEquals(3, withBlock.rules().minExact());
        assertEquals(4, withBlock.rules().minNear());
        assertEquals(1, withBlock.rules().maxEdit());
        String[] corpus = {"PUTA", "PUT4", "PVTA", "PUXTA", "PTA", "VERGA", "V3RGA", "CTM", "CT", "NAZI", "N4ZI", "H1TLER", "LOL", "ZZZ", "KKK", "AB", "PENELOPE", "PIJAMA",
                "CULO", "CUL0", "FUCK", "FVCK", "SHIT", "5HIT", "PORNO", "ADMIN", "OWNER", "RKS", "ABCDE", "9OL"};
        for (String s : corpus) {
            assertEquals(without.tag(s, false).isOk(), withBlock.tag(s, false).isOk(), s);
            assertEquals(without.tag(s, false).toString(), withBlock.tag(s, false).toString(), s);
            assertEquals(without.clanName(s, false).toString(), withBlock.clanName(s, false).toString(), s);
        }
        // the old static entry points use the defaults too
        assertEquals(TagSanitizer.tag("PUTA", Set.of(), List.of("puta")).toString(), TagSanitizer.tag("PUTA", Set.of(), List.of("puta"), List.of(), TextRules.DEFAULT).toString());
    }

    @Test
    void customConfusableIsAppliedToMatchingOnly() {
        assertTrue(lists("").tag("9OL", false).isOk(), "9 is not a G by default");
        TagLists custom = lists(",\"matcher\":{\"confusables\":{\"9\":\"G\"}}");
        assertFalse(custom.tag("9OL", false).isOk());
        // the UNIQUE-key skeleton is untouched by the overlay
        assertEquals("GOI", TagSanitizer.skeleton("9OL", custom.rules().confusables()));
        assertEquals("9OI", TagSanitizer.skeleton("9OL"));
    }

    @Test
    void thresholdsAndEditDistanceAreConfigurable() {
        // minExactLength 3 (default) ignores the 2-letter entry "ab"; 2 matches it
        assertTrue(lists("").tag("XABX", false).isOk());
        assertFalse(lists(",\"matcher\":{\"minExactLength\":2}").tag("XABX", false).isOk());
        // near-miss: PXXA is 2 edits from PUTA
        assertTrue(lists("").tag("PXXA", false).isOk());
        assertFalse(lists(",\"matcher\":{\"maxEditDistance\":2}").tag("PXXA", false).isOk());
        // 0 turns the near-miss refusal off: PUXTA is 1 edit from PUTA
        assertFalse(lists("").tag("PUXTA", false).isOk());
        assertTrue(lists(",\"matcher\":{\"maxEditDistance\":0}").tag("PUXTA", false).isOk());
        // minNearLength 5 skips PUTA (4 letters) for the near-miss
        assertTrue(lists(",\"matcher\":{\"minNearLength\":5}").tag("PUXTA", false).isOk());
    }

    @Test
    void extraCharactersWidenTheCharset() {
        assertFalse(lists("").tag("A_B", false).isOk());
        assertTrue(lists(",\"matcher\":{\"tagChars\":\"_\"}").tag("A_B", false).isOk());
        assertFalse(lists("").clanName("Mi-Clan", false).isOk());
        assertTrue(lists(",\"matcher\":{\"nameExtraChars\":\"-\"}").clanName("Mi-Clan", false).isOk());
    }

    @Test
    void invalidMatcherValuesAreRejected() {
        for (String bad : new String[]{"{\"minExactLength\":1}", "{\"maxEditDistance\":3}", "{\"minExactLength\":\"tres\"}", "{\"confusables\":{\"ab\":\"G\"}}",
                "{\"confusables\":{\"9\":\"GG\"}}", "{\"tagChars\":\"<\"}", "{\"nameExtraChars\":\"a b\"}", "[]"}) {
            assertThrows(IllegalArgumentException.class, () -> lists(",\"matcher\":" + bad), bad);
        }
    }

    @Test
    void badwordsReloadAppliesAndKeepsTheOldRulesOnError() throws Exception {
        ConfigManager cm = manager();
        TagLists l = new TagLists();
        l.loadInitial(cm);
        cm.register(l);
        assertEquals(3, l.rules().minExact());
        Path file = dir.resolve(TagLists.FILE);
        JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject m = new JsonObject();
        m.addProperty("minExactLength", 5);
        o.add("matcher", m);
        ConfigManager.writeAtomic(file, o.toString());
        assertFalse(ConfigManager.hasErrors(cm.reload()));
        assertEquals(5, l.rules().minExact());
        m.addProperty("minExactLength", 1);
        ConfigManager.writeAtomic(file, o.toString());
        List<String> bad = cm.reload();
        assertTrue(bad.stream().anyMatch(x -> x.startsWith("ERROR badwords.json") && x.contains("minExactLength")), bad.toString());
        assertEquals(5, l.rules().minExact());
    }
}
