package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TagSanitizerTest {
    private static final Set<String> RESERVED = Set.of("ADMIN", "STAFF", "OWNER");
    private static final List<String> BAD = List.of("puta", "nazi");

    private static String okValue(Result<TagSanitizer.Sanitized> r) {
        assertTrue(r.isOk(), () -> "expected Ok but was " + r);
        return ((Result.Ok<TagSanitizer.Sanitized>) r).value().value();
    }

    private static ErrorCode code(Result<?> r) {
        assertFalse(r.isOk(), "expected Err");
        return ((Result.Err<?>) r).code();
    }

    // ------------------------------------------------------------ tag
    @Test
    void tagIsUppercasedAndTrimmed() {
        assertEquals("RKS", okValue(TagSanitizer.tag("  rks ", RESERVED, BAD)));
        assertEquals("\u00D1U", okValue(TagSanitizer.tag("\u00F1u", RESERVED, BAD)));
        assertEquals("RKS", okValue(TagSanitizer.tag("\uFF32\uFF2B\uFF33", RESERVED, BAD))); // fullwidth, NFKC
    }

    @Test
    void tagLengthBounds() {
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("R", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("ROCKET", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag(null, RESERVED, BAD)));
        assertTrue(TagSanitizer.tag("AB", RESERVED, BAD).isOk());
        assertTrue(TagSanitizer.tag("ABCDE", RESERVED, BAD).isOk());
    }

    @Test
    void tagRejectsInsteadOfTrimmingSilently() {
        String[] vectors = {
                "R K",                    // inner space
                "<b>",                    // MiniMessage
                "R&S",                    // ampersand
                "R\u00A7S",               // section sign
                "R\u200BK",               // zero width space
                "\u202EKSR",              // bidi override
                "\u0420\u041A\u0421",     // Cyrillic look-alike of RKC
                "\u03A1\u039A\u03A3",     // Greek
                "\uE600K",                // PUA glyph (badge range)
                "R\u0301\u0302K",         // zalgo
                "R-K", "R.K", "R_K", "R!K", "R\nK", "R\tK",
        };
        for (String v : vectors) {
            Result<TagSanitizer.Sanitized> r = TagSanitizer.tag(v, RESERVED, BAD);
            assertFalse(r.isOk(), "should reject: " + v.codePoints().mapToObj(Integer::toHexString).toList());
        }
    }

    @Test
    void reservedWordsAreCaughtThroughConfusables() {
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("admin", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("ADM1N", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_TAG, code(TagSanitizer.tag("5TAFF", RESERVED, BAD)));
        assertTrue(TagSanitizer.tag("ADMIN", Set.of(), BAD).isOk(), "staff bypass passes an empty reserved set");
    }

    @Test
    void badwordsAreCaughtOnTheSkeleton() {
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.tag("PUTA", RESERVED, BAD)));
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.tag("PUT4", RESERVED, BAD)));   // leetspeak
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.tag("PUUTA", RESERVED, BAD)));  // repeats collapse
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.tag("N4Z1", RESERVED, BAD)));
        assertTrue(TagSanitizer.tag("RKS", RESERVED, BAD).isOk());
    }

    @Test
    void allowListRemovesInnocentFragments() {
        List<String> bad = List.of("pene");
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.clanName("Pene Club", Set.of(), bad)));
        assertEquals(ErrorCode.BAD_WORD, code(TagSanitizer.clanName("Penelope Cruz", Set.of(), bad)));
        assertTrue(TagSanitizer.clanName("Penelope Cruz", Set.of(), bad, List.of("penelope")).isOk());
    }

    // ------------------------------------------------------------ skeleton
    @Test
    void skeletonFoldsConfusables() {
        assertEquals("ROCK", TagSanitizer.skeleton("R0CK"));
        assertEquals("PUTA", TagSanitizer.skeleton("PUT4"));
        assertEquals("POCK", TagSanitizer.skeleton("\u0420\u041E\u0421\u041A"));          // Cyrillic
        assertEquals(TagSanitizer.skeleton("ABE"), TagSanitizer.skeleton("\u0391\u0392\u0395")); // Greek
        assertEquals("MK", TagSanitizer.skeleton("RNK"));                                   // rn to m
        assertEquals(TagSanitizer.skeleton("NU"), TagSanitizer.skeleton("\u00D1U"));        // N-tilde folds for uniqueness only
        assertEquals("I", TagSanitizer.skeleton("1L1"));                                    // 1 / I / L family and repeats
        assertEquals("ABC", TagSanitizer.skeleton("A.B-C"));                                // punctuation dropped
        assertEquals("", TagSanitizer.skeleton("\u200B\u200D"));
        assertEquals("", TagSanitizer.skeleton(null));
    }

    @Test
    void skeletonIsIdempotent() {
        for (String s : List.of("R0CK", "ADM1N", "Los Rockets", "N4Z1", "\u0420\u041E\u0421\u041A", "RRNN", "VVIN")) {
            String once = TagSanitizer.skeleton(s);
            assertEquals(once, TagSanitizer.skeleton(once), "not idempotent for " + s);
        }
    }

    @Test
    void nearBadwordFlagsOneEditAway() {
        assertTrue(TagSanitizer.nearBadword(TagSanitizer.skeleton("PUTO"), List.of("puta")));
        assertTrue(TagSanitizer.nearBadword(TagSanitizer.skeleton("VERGO"), List.of("verga")));
        assertFalse(TagSanitizer.nearBadword(TagSanitizer.skeleton("ROCKS"), List.of("puta")));
        assertFalse(TagSanitizer.nearBadword(TagSanitizer.skeleton("RKS"), List.of("nazi")));
    }

    // ------------------------------------------------------------ clan name
    @Test
    void clanNameRules() {
        assertEquals("Los Rockets", okValue(TagSanitizer.clanName("  Los   Rockets  ", RESERVED, BAD)));
        assertEquals("\u00D1and\u00FA", okValue(TagSanitizer.clanName("\u00D1and\u00FA", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("ab", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("A".repeat(17), RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("Ro<ket", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("\u041A\u043B\u0430\u043D", RESERVED, BAD))); // Cyrillic
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("Rock\u0000", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("Rock\u200Bets", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("12345", RESERVED, BAD)));              // needs a letter
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("Staff Team", RESERVED, BAD)));        // reserved token
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName("\u00A7aRocket", RESERVED, BAD)));
        assertEquals(ErrorCode.INVALID_NAME, code(TagSanitizer.clanName(null, RESERVED, BAD)));
    }

    @Test
    void clanNameUniquenessSkeletonMatchesLookalikes() {
        String a = ((Result.Ok<TagSanitizer.Sanitized>) TagSanitizer.clanName("Rocket Team", Set.of(), List.of())).value().skeleton();
        String b = ((Result.Ok<TagSanitizer.Sanitized>) TagSanitizer.clanName("R0cket  Te4m", Set.of(), List.of())).value().skeleton();
        assertEquals(a, b);
    }

    // ------------------------------------------------------------ free text
    @Test
    void freeTextAcceptsPlainSpanish() {
        assertEquals("Hola mundo", ((Result.Ok<String>) TagSanitizer.freeText("  Hola   mundo ", 40)).value());
        assertEquals("Cami\u00F3n \u00F1and\u00FA", ((Result.Ok<String>) TagSanitizer.freeText("Cami\u00F3n \u00F1and\u00FA", 40)).value());
        assertEquals("\u00F1", ((Result.Ok<String>) TagSanitizer.freeText("n\u0303", 10)).value()); // NFC composes the lone tilde
        assertEquals("", ((Result.Ok<String>) TagSanitizer.freeText(null, 10)).value());
        assertEquals("", ((Result.Ok<String>) TagSanitizer.freeText("   ", 10)).value());
    }

    @Test
    void freeTextRejectsInjectionAndInvisibles() {
        String[] vectors = {
                "Hola <red>x</red>", "a > b", "A&b", "\u00A7aHola", "Hola\u200Bmundo", "Hola\u202Emundo", "Hola\nmundo", "Hola\tmundo",
                "Hola \uE000", "a\u0300\u0301\u0302", "x\u0336y", "<click:run_command:/op>", "\u2028", "\uFFFE",
        };
        for (String v : vectors) {
            assertFalse(TagSanitizer.freeText(v, 100).isOk(), "should reject: " + v.codePoints().mapToObj(Integer::toHexString).toList());
        }
        assertFalse(TagSanitizer.freeText("abcdef", 5).isOk());
    }
}
