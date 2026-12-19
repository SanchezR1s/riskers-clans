package com.cobblegames.clans.chat;

import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Pure helpers of the clan chat: sanitising and template rendering. */
class ChatTextTest {

    @Test
    void stripsSectionSignControlAndPrivateUseGlyphs() {
        String forged = "hola §c mundo \u0007 que\ttal\n";   // section sign, rank-badge PUA glyph, bell, tab, newline
        ChatText.Clean c = ChatText.sanitize(forged, false, 200);
        assertTrue(c.ok());
        assertEquals("hola c mundo que tal", c.text());
    }

    @Test
    void ampersandCodesAreStrippedUnlessAllowed() {
        assertEquals("rojo azul", ChatText.sanitize("&crojo &#00ff00azul", false, 50).text());
        assertEquals(ChatText.Problem.EMPTY, ChatText.sanitize("&&cc", false, 50).problem(), "nested code must not survive a single pass");
        assertFalse(ChatText.sanitize("&&cc hola", false, 50).text().contains("&c"));
        assertEquals("&crojo", ChatText.sanitize("&crojo", true, 50).text());
    }

    @Test
    void lengthCountsVisibleCharactersAfterStripping() {
        assertTrue(ChatText.sanitize("&c&c&c&c&c&c&c&c&c&c&chola", false, 8).ok());          // codes removed first
        assertEquals(ChatText.Problem.TOO_LONG, ChatText.sanitize("x".repeat(9), false, 8).problem());
        assertEquals(ChatText.Problem.TOO_LONG, ChatText.sanitize("x".repeat(100_000), false, 8).problem());
        assertTrue(ChatText.sanitize("&c&chola", true, 4).ok(), "codes of an allowed message do not count");
        assertEquals(ChatText.Problem.EMPTY, ChatText.sanitize("  &c § ", false, 50).problem());
        assertEquals(ChatText.Problem.EMPTY, ChatText.sanitize(null, false, 50).problem());
    }

    @Test
    void renderCarriesTheTemplateStyleAndKeepsPlayerTextLiteral() {
        Text out = ChatText.render("&8[&bClan&8] {tag} &f{jugador}&7: &f{mensaje}", Map.of("tag", Text.literal("[ABC]")),
                Map.of("jugador", "Ash", "mensaje", "&chola"), "mensaje", false);
        assertEquals("[Clan] [ABC] Ash: &chola", out.getString(), "no format permission: the & stays literal text");
        Text fmt = ChatText.render("&f{mensaje}", Map.of(), Map.of("mensaje", "&chola"), "mensaje", true);
        assertEquals("hola", fmt.getString(), "with permission the code is consumed");
    }

    @Test
    void emptyTagEatsItsTrailingSpace() {
        Text out = ChatText.render("A {tag} B", Map.of("tag", Text.empty()), Map.of(), "mensaje", false);
        assertEquals("A B", out.getString());
    }

    @Test
    void unknownPlaceholderStaysVisible() {
        assertEquals("x {nada}", ChatText.render("x {nada}", Map.of(), Map.of(), "mensaje", false).getString());
    }
}
