package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The 10-25 live trap: "/clan tag nombre-color aet" was stored and every later aplicar failed. */
class TagEditsTest {
    private static final JsonTagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());

    /** Same shape as DefaultTagService.preview: letters (simplified rule), then the catalogue. */
    private static final Function<TagSpec, Result<TagRender>> PREVIEW = s -> {
        TagSpec n = TagPolicy.normalize(s);
        if (!n.text().isEmpty() && !n.text().matches("[A-Z0-9Ñ]{2,5}")) return Result.err(ErrorCode.INVALID_TAG, "charset");
        Result<List<TagCatalog.Item>> items = TagPolicy.items(n, CAT);
        if (items instanceof Result.Err<List<TagCatalog.Item>> e) return Result.err(e.code(), e.detail());
        return Result.ok(TagRenderer.render(n, TagPolicy.MAX_TIER, ClanState.ACTIVE, CAT));
    };

    private static final TagSpec STORED = new TagSpec("ROJO", "star", "round", "red", "", "");

    @Test
    void badNameColourIsRefusedAndTheDraftStays() {
        TagEdits.Outcome o = TagEdits.apply(STORED, "nombre-color", "aet", PREVIEW);
        assertFalse(o.accepted());
        assertEquals("name_color:aet", o.error().detail());
        assertEquals(TagPolicy.normalize(STORED), o.next());
    }

    @Test
    void editStartsFromTheStoredTagSoOtherFieldsSurvive() {
        TagEdits.Outcome o = TagEdits.apply(STORED, "emoji", "heart", PREVIEW);
        assertTrue(o.accepted());
        assertEquals(new TagSpec("ROJO", "heart", "round", "red", "", ""), o.next());
    }

    @Test
    void cleanedSpanishInputIsAccepted() {
        String v = TagInput.parse("nombre-color", "<rojo>", Map.of()).value();
        TagEdits.Outcome o = TagEdits.apply(STORED, "nombre-color", v, PREVIEW);
        assertTrue(o.accepted());
        assertEquals("red", o.next().nameColor());
    }

    @Test
    void badLettersAreRefused() {
        assertFalse(TagEdits.apply(STORED, "texto", "TOOLONG", PREVIEW).accepted());
        assertTrue(TagEdits.apply(STORED, "texto", "AETHE", PREVIEW).accepted());
    }

    @Test
    void clearingAFieldGoesBackToItsDefault() {
        TagEdits.Outcome o = TagEdits.apply(STORED, "emoji", "", PREVIEW);
        assertTrue(o.accepted());
        assertEquals("", o.next().emoji());
        assertEquals("white", TagEdits.apply(STORED, "color", "", PREVIEW).next().color());
    }

    @Test
    void anAlreadyBrokenDraftCanStillBeFixed() {
        TagSpec broken = new TagSpec("ROJO", "", "square", "white", "", "aet");
        TagEdits.Outcome o = TagEdits.apply(broken, "color", "red", PREVIEW);
        assertTrue(o.accepted(), "other fields stay editable");
        TagEdits.Outcome fix = TagEdits.apply(o.next(), "nombre-color", "aqua", PREVIEW);
        assertTrue(fix.accepted());
        assertTrue(PREVIEW.apply(fix.next()) instanceof Result.Ok<TagRender>);
    }

    @Test
    void noStoredSpecMeansBlankDefaults() {
        TagEdits.Outcome o = TagEdits.apply(null, "color", "gold", PREVIEW);
        assertTrue(o.accepted());
        assertEquals(new TagSpec("", "", "square", "gold", "", ""), o.next());
    }
}
