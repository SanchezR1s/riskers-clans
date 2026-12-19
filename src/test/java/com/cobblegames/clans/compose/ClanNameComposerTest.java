package com.cobblegames.clans.compose;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.tag.JsonTagCatalog;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClanNameComposerTest {
    private static final TagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());
    private static final String BADGE = "<white></white> <color:#ff5555>Risker</color>";

    private static TagRender tag(String text, String emoji) {
        return TagRenderer.render(new TagSpec(text, emoji, "square", "red", "", ""), 7, ClanState.ACTIVE, CAT);
    }

    private static ClanNameComposer.Result c(String name, TagRender t, String leader, int max) {
        return ClanNameComposer.compose(new ClanNameComposer.Input(name, t, leader, max));
    }

    @Test
    void clanMemberGetsTagThenName() {
        var r = c("Bravo", tag("PRB", ""), null, 32);
        assertEquals("<#ff5555>[PRB]</#ff5555> Bravo", r.miniMessage());
        assertEquals("[PRB] Bravo", r.plain());
    }

    @Test
    void noTagNoLeaderMeansNoNickname() {
        assertNull(c("Bravo", TagRender.EMPTY, null, 32).miniMessage());
        assertNull(c("Bravo", null, "  ", 32).miniMessage());
    }

    @Test
    void leaderWithClanGetsTagBadgeName() {
        var r = c("Risker", tag("PRB", ""), BADGE, 40);
        assertEquals("<#ff5555>[PRB]</#ff5555> " + BADGE, r.miniMessage());
        assertEquals("[PRB]  Risker", r.plain());
        assertFalse(r.droppedBadge());
    }

    @Test
    void leaderWithoutClanKeepsTheGymNicknameOnly() {
        var r = c("Risker", TagRender.EMPTY, BADGE, 32);
        assertEquals(BADGE, r.miniMessage());
    }

    @Test
    void emojiIsDroppedFirstWhenTooLong() {
        TagRender t = tag("ABCDE", "flame");
        assertTrue(t.chat().startsWith("<#ffffff>"), "catalogue emoji present: " + t.chat());
        String name = "SixteenCharName_";
        var full = c(name, t, null, 64);
        assertEquals(1 + 7 + 1 + 16, ClanNameComposer.visible(full.miniMessage()));
        var capped = c(name, t, null, 24);
        assertTrue(capped.droppedEmoji());
        assertEquals("[ABCDE] " + name, capped.plain());
    }

    @Test
    void badgeIsDroppedBeforeTheNameIsEverCut() {
        var r = c("LongNameAbcdef_", tag("ABCDE", ""), BADGE, 17);
        assertTrue(r.droppedBadge());
        assertEquals("[ABCDE] LongNameAbcdef_", r.plain());
        assertTrue(r.miniMessage().endsWith(" LongNameAbcdef_"), "the real name is always kept");
    }

    @Test
    void frozenClanShowsTheGreyTag() {
        TagRender frozen = TagRenderer.render(new TagSpec("PRB", "flame", "square", "aurora", "shine", ""), 7, ClanState.FROZEN, CAT);
        var r = c("Bravo", frozen, null, 32);
        assertEquals("<#888888>[PRB]</#888888> Bravo", r.miniMessage());
    }

    @Test
    void nameMetacharactersAreStripped() {
        var r = c("<red>Evil\\", tag("PRB", ""), null, 32);
        assertEquals("<#ff5555>[PRB]</#ff5555> redEvil", r.miniMessage());
        assertEquals(ClanNameComposer.Result.NONE, c("<>", tag("PRB", ""), null, 32));
    }

    @Test
    void defaultCapAppliesWhenSettingIsZero() {
        var r = c("Bravo", tag("PRB", ""), null, 0);
        assertNotNull(r.miniMessage());
    }
}
