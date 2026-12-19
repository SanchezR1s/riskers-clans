package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TagListsTest {
    private static final TagLists LISTS = TagLists.of(TagLists.defaultJson());

    private static ErrorCode code(Result<?> r) {
        assertFalse(r.isOk(), "expected Err but was " + r);
        return ((Result.Err<?>) r).code();
    }

    @Test
    void defaultListsAreLoadedAndNormalTagsPass() {
        assertFalse(LISTS.badwords().isEmpty());
        assertTrue(LISTS.tag("RKS", false).isOk());
        assertTrue(LISTS.tag("\u00D1AND", false).isOk());
        assertTrue(LISTS.clanName("Los Rockets", false).isOk());
    }

    @Test
    void reservedWordsOnlyBlockNonStaff() {
        assertEquals(ErrorCode.INVALID_TAG, code(LISTS.tag("CLAN", false)));
        assertEquals(ErrorCode.INVALID_TAG, code(LISTS.tag("0WNER", false)));
        assertEquals(ErrorCode.INVALID_TAG, code(LISTS.tag("elite", false)));
        assertTrue(LISTS.tag("CLAN", true).isOk());
        assertEquals(ErrorCode.INVALID_NAME, code(LISTS.clanName("Los Mod", false)));
        assertTrue(LISTS.clanName("Los Mod", true).isOk());
    }

    @Test
    void badwordsBlockEvenStaff() {
        assertEquals(ErrorCode.BAD_WORD, code(LISTS.tag("NAZI", true)));
        assertEquals(ErrorCode.BAD_WORD, code(LISTS.tag("N4Z1", false)));
        assertEquals(ErrorCode.BAD_WORD, code(LISTS.clanName("Pene Club", false)));
        assertTrue(LISTS.clanName("Penelope Club", false).isOk(), "allow list protects innocent words");
        assertTrue(LISTS.clanName("Calculo Mental", false).isOk());
    }

    @Test
    void nearBadwordTagsAreRefusedNotPending() {
        assertTrue(LISTS.nearBadword(TagSanitizer.skeleton("VERGO")));
        assertFalse(LISTS.nearBadword(TagSanitizer.skeleton("RKS")));
        Result<TagSanitizer.Sanitized> r = LISTS.tag("VERGO", false);
        assertEquals(ErrorCode.BAD_WORD, code(r));
        assertEquals(TagLists.NEAR_BADWORD, ((Result.Err<TagSanitizer.Sanitized>) r).detail());
        assertTrue(LISTS.tag("VERGO", true).isOk(), "staff bypass the near-miss refusal (never an exact bad word)");
        assertTrue(LISTS.tag("RKS", false).isOk());
    }

    @Test
    void invalidJsonIsRejectedAtParseTime() {
        assertThrows(IllegalArgumentException.class, () -> TagLists.of("[]"));
        assertThrows(IllegalArgumentException.class, () -> TagLists.of("nope"));
    }
}
