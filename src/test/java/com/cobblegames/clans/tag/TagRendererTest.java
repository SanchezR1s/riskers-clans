package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TagRendererTest {
    private static final TagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());

    private static TagSpec spec(String text, String emoji, String bracket, String color, String effect, String nameColor) {
        return new TagSpec(text, emoji, bracket, color, effect, nameColor);
    }

    private static String stripLegacy(String s) { return s.replaceAll("&#[0-9A-Fa-f]{6}", "").replaceAll("&[0-9a-f]$", ""); }

    @Test
    void solidColourRendersAllSurfaces() {
        TagRender r = TagRenderer.render(spec("RKS", "", "square", "red", "", ""), 0, ClanState.ACTIVE, CAT);
        assertEquals("<#ff5555>[RKS]</#ff5555>", r.chat());
        assertEquals("&#FF5555[RKS]", r.tab());
        assertEquals(r.tab(), r.nametag(), "nametag is the same string as the tablist");
        assertEquals("[RKS]", r.plain());
    }

    @Test
    void frozenIsGreyWithoutEmojiOrEffect() {
        TagRender r = TagRenderer.render(spec("RKS", "flame", "square", "aurora", "shine", "red"), 5, ClanState.FROZEN, CAT);
        assertEquals("<#888888>[RKS]</#888888>", r.chat());
        assertEquals("&#888888[RKS]", r.tab());
        assertEquals("[RKS]", r.plain());
    }

    @Test
    void disbandedOrBlankRendersNothing() {
        assertEquals(TagRender.EMPTY, TagRenderer.render(spec("RKS", "", "square", "red", "", ""), 5, ClanState.DISBANDED, CAT));
        assertEquals(TagRender.EMPTY, TagRenderer.render(spec("", "", "square", "red", "", ""), 5, ClanState.ACTIVE, CAT));
        assertEquals(TagRender.EMPTY, TagRenderer.render(null, 5, ClanState.ACTIVE, CAT));
    }

    @Test
    void gradientExpandsPerCharacterInTabAndUsesGradientTagInChat() {
        TagRender r = TagRenderer.render(spec("RKS", "", "square", "sunset", "", ""), 2, ClanState.ACTIVE, CAT);
        assertEquals("<gradient:#ff7e5f:#feb47b>[RKS]</gradient>", r.chat());
        assertTrue(r.tab().startsWith("&#FF7E5F["), r.tab());
        assertTrue(r.tab().endsWith("]"), r.tab());
        assertEquals("[RKS]", stripLegacy(r.tab()));
        assertTrue(r.tab().length() <= TagRenderer.MAX_LEGACY_LENGTH);
    }

    @Test
    void tabNeverExceedsTheLegacyLimit() {
        String[] colors = {"aurora", "inferno", "sunset", "neon", "#12abef,#ff00aa,#ffee00"};
        for (String c : colors) {
            for (String text : new String[]{"AB", "ABCDE"}) {
                TagRender r = TagRenderer.render(spec(text, "pokeball", "square", c, "shine", "red"), 5, ClanState.ACTIVE, CAT);
                assertTrue(r.tab().length() <= TagRenderer.MAX_LEGACY_LENGTH, c + " " + text + " -> " + r.tab().length() + " " + r.tab());
                assertEquals("\uE600[" + text + "]", stripLegacy(r.tab()), c + " " + text);
                assertTrue(r.tab().endsWith("&c"), "name colour code is last: " + r.tab());
            }
        }
    }

    @Test
    void emojiIsTintedWhiteAndFirst() {
        TagRender r = TagRenderer.render(spec("RKS", "pokeball", "square", "red", "", ""), 0, ClanState.ACTIVE, CAT);
        assertTrue(r.chat().startsWith("<#ffffff>\uE600</#ffffff>"), r.chat());
        assertTrue(r.tab().startsWith("&#FFFFFF\uE600"), r.tab());
        assertEquals("[RKS]", r.plain(), "plain has no emoji");
    }

    @Test
    void bracketStylesAndMiniMessageEscaping() {
        TagRender angle = TagRenderer.render(spec("RKS", "", "angle", "red", "", ""), 1, ClanState.ACTIVE, CAT);
        assertTrue(angle.chat().contains("\\<RKS>"), angle.chat());
        assertEquals("<RKS>", angle.plain());
        TagRender none = TagRenderer.render(spec("RKS", "", "none", "red", "", ""), 1, ClanState.ACTIVE, CAT);
        assertEquals("RKS", none.plain());
    }

    @Test
    void shineAddsALightMidpoint() {
        TagRender r = TagRenderer.render(spec("RKS", "", "square", "red", "shine", ""), 3, ClanState.ACTIVE, CAT);
        assertTrue(r.chat().startsWith("<gradient:#ff5555:"), r.chat());
        assertTrue(r.chat().contains(":#ff5555>"), r.chat());
    }

    @Test
    void nameColourAppendsTheTeamColourCode() {
        TagRender r = TagRenderer.render(spec("RKS", "", "square", "red", "", "gold"), 0, ClanState.ACTIVE, CAT);
        assertTrue(r.tab().endsWith("&6"), r.tab());
        assertFalse(r.chat().contains("&6"));
        assertFalse(r.plain().contains("&"));
    }

    @Test
    void malformedSpecNeverThrows() {
        TagRender r = TagRenderer.render(spec("RKS", "nope", "nope", "nope", "nope", "nope"), 5, ClanState.ACTIVE, CAT);
        assertEquals("[RKS]", r.plain());
        assertFalse(r.chat().isEmpty());
        TagRender r2 = TagRenderer.render(spec("RKS", "", "square", "#zzzzzz", "", ""), 5, ClanState.ACTIVE, CAT);
        assertEquals("[RKS]", r2.plain());
    }

    // ------------------------------------------------------------ degradation
    @Test
    void degradeReplacesLockedItemsWithTheBestAllowedSubstitute() {
        TagSpec d = TagRenderer.degrade(spec("RKS", "flame", "round", "aurora", "shine", "red"), 1, CAT);
        assertEquals("aqua", d.color(), "premium gradient falls to the nearest allowed solid of its first stop");
        assertEquals("", d.effect());
        assertEquals("flame", d.emoji(), "tier-1 emoji stays at tier 1");
        assertEquals("round", d.bracket());
        assertEquals("red", d.nameColor());

        TagSpec d0 = TagRenderer.degrade(spec("RKS", "flame", "round", "aurora", "shine", ""), 0, CAT);
        assertEquals("", d0.emoji());
        assertEquals("square", d0.bracket());
    }

    @Test
    void degradeKeepsPermittedCustomColoursAndDropsOthers() {
        assertEquals("#ff00aa", TagRenderer.degrade(spec("RKS", "", "square", "#ff00aa", "", ""), 2, CAT).color());
        String low = TagRenderer.degrade(spec("RKS", "", "square", "#ff00aa", "", ""), 1, CAT).color();
        assertFalse(low.startsWith("#"), low);
        assertTrue(CAT.find("color", low).isPresent());
        // 3-stop custom with only 2-stop rights keeps the outer stops
        assertEquals("#ff0000,#0000ff", TagRenderer.degrade(spec("RKS", "", "square", "#ff0000,#00ff00,#0000ff", "", ""), 2, CAT).color());
    }

    @Test
    void animatedEffectFallsBackToTheBestStaticOne() {
        String json = JsonTagCatalog.defaultJson().replace("\"id\": \"rainbow\", \"type\": \"animated\", \"minLevel\": 5, \"minTier\": 4, \"enabled\": false",
                "\"id\": \"rainbow\", \"type\": \"animated\", \"minLevel\": 5, \"minTier\": 4, \"enabled\": true");
        TagCatalog cat = JsonTagCatalog.of(json);
        assertTrue(cat.find("effect", "rainbow").isPresent());
        assertEquals("shine", TagRenderer.degrade(spec("RKS", "", "square", "red", "rainbow", ""), 3, cat).effect());
        assertEquals("", TagRenderer.degrade(spec("RKS", "", "square", "red", "rainbow", ""), 2, cat).effect());
        assertEquals("rainbow", TagRenderer.degrade(spec("RKS", "", "square", "red", "rainbow", ""), 4, cat).effect());
        // statically rendered rainbow still produces a multi-stop gradient
        TagRender r = TagRenderer.render(spec("RKS", "", "square", "red", "rainbow", ""), 4, ClanState.ACTIVE, cat);
        assertTrue(r.chat().startsWith("<gradient:#ff5555:#ffaa00:"), r.chat());
    }

    @Test
    void disabledCatalogueEntriesDegradeAway() {
        // snow is shipped with enabled=false (no art yet)
        assertTrue(CAT.find("emoji", "snow").isEmpty());
        assertEquals("", TagRenderer.degrade(spec("RKS", "snow", "square", "red", "", ""), 5, CAT).emoji());
    }

    @Test
    void frozenOverridesAStoredColourfulRender() {
        TagRender stored = TagRenderer.render(spec("FLM", "", "[]", "#FF5555", "", ""), 7, ClanState.ACTIVE, CAT);
        TagRender f = TagRenderer.frozen(stored);
        assertEquals(stored.plain(), f.plain());
        assertTrue(f.chat().startsWith("<#888888>"), f.chat());
        assertTrue(f.tab().startsWith("&#888888"), f.tab());
        assertFalse(f.chat().contains("FF5555"));
        assertEquals(TagRender.EMPTY, TagRenderer.frozen(TagRender.EMPTY));
    }
}
