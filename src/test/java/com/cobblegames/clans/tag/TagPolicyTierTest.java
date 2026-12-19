package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TagPolicyTierTest {
    private static final TagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());
    private static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final long NOW = 1_800_000_000L;

    // ------------------------------------------------------------ catalogue
    @Test
    void defaultCatalogueParsesAndHonoursThePhaseZeroRanges() {
        assertTrue(CAT.find("color", "white").isPresent());
        assertTrue(CAT.find("bracket", "square").isPresent());
        assertEquals(3, CAT.tierOfRank("elite"));
        assertEquals(5, CAT.tierOfRank("LEYENDA"));
        assertEquals(1, CAT.tierOfRank(""), "no paid rank is tier 1");
        assertEquals(1, CAT.tierOfRank("nope"));
        for (TagCatalog.Item e : CAT.all("emoji")) {
            int cp = e.display().codePointAt(0);
            assertTrue(cp >= 0xE600 && cp <= 0xE67F, e.id());
        }
        assertEquals(11, CAT.all("emoji").size(), "0.1.4 ships 11 enabled glyphs (shield, sword, crown added)");
        assertEquals(4, CAT.all("effect").size(), "0.1.4: shine + rainbow, fire, ice (static palette gradients); pulse stays off (no palette = plain colour)");
        // no catalogue colour may imitate the frozen grey
        for (TagCatalog.Item c : CAT.all("color")) {
            for (int stop : TagColors.parseStops(c.display())) {
                assertTrue(TagColors.distance(stop, ContrastCheck.FROZEN_GREY) >= ContrastCheck.MIN_GREY_DISTANCE, c.id());
            }
        }
    }

    @Test
    void badCataloguesAreRejectedWithAMessage() {
        String noWhite = JsonTagCatalog.defaultJson().replace("\"id\": \"white\"", "\"id\": \"snowy\"");
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(noWhite));
        String badGlyph = JsonTagCatalog.defaultJson().replace("\\uE600", "\\uE700");
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(badGlyph));
        String dup = JsonTagCatalog.defaultJson().replace("\"id\": \"yellow\"", "\"id\": \"white\"");
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of(dup));
        assertThrows(IllegalArgumentException.class, () -> JsonTagCatalog.of("not json"));
    }

    // ------------------------------------------------------------ policy
    @Test
    void lockReasonsAreExactSpanish() {
        TagCatalog.Item it = new TagCatalog.Item("x", "color", 4, 3, "#ff0000");
        assertEquals("Requiere nivel 4 de clan y rango Elite del l\u00EDder", TagPolicy.lockReason(it, 2, 1).orElseThrow());
        assertEquals("Requiere nivel 4 de clan", TagPolicy.lockReason(it, 2, 3).orElseThrow());
        assertEquals("Requiere rango Elite del l\u00EDder", TagPolicy.lockReason(it, 4, 2).orElseThrow());
        assertTrue(TagPolicy.lockReason(it, 4, 3).isEmpty());
        assertTrue(TagPolicy.lockReason(it, 5, 5).isEmpty());
    }

    @Test
    void effectiveTierNeedsLevelAndRank() {
        assertEquals(0, TagPolicy.effectiveTier(1, 5));
        assertEquals(1, TagPolicy.effectiveTier(2, 5));
        assertEquals(3, TagPolicy.effectiveTier(5, 3));
        assertEquals(5, TagPolicy.effectiveTier(5, 5));
        assertEquals(1, TagPolicy.effectiveTier(5, 1));
        assertEquals(2, TagPolicy.effectiveTier(3, 4));
    }

    @Test
    void itemsResolveAndCustomColoursAreContrastChecked() {
        TagSpec ok = TagPolicy.normalize(new TagSpec("RKS", "flame", "round", "#ff00aa", "", "gold"));
        Result<List<TagCatalog.Item>> r = TagPolicy.items(ok, CAT);
        assertTrue(r.isOk());
        assertEquals(2, TagPolicy.requiredTier(ok, CAT), "custom solid needs tier 2");

        for (String bad : new String[]{"#000000", "#ffffff", "#888888", "#8a8a8a", "#12", "#ff00zz", "#aaaaaa,#bbbbbb,#cccccc,#dddddd"}) {
            Result<List<TagCatalog.Item>> rr = TagPolicy.items(TagPolicy.normalize(new TagSpec("RKS", "", "square", bad, "", "")), CAT);
            assertFalse(rr.isOk(), bad);
            assertEquals(ErrorCode.INVALID_TAG, ((Result.Err<?>) rr).code(), bad);
        }
        assertFalse(TagPolicy.items(TagPolicy.normalize(new TagSpec("RKS", "snow", "square", "red", "", "")), CAT).isOk(), "disabled emoji");
        assertFalse(TagPolicy.items(TagPolicy.normalize(new TagSpec("RKS", "", "square", "red", "", "chartreuse")), CAT).isOk());
    }

    @Test
    void contrastCheckBand() {
        assertTrue(ContrastCheck.acceptable(0xFF5555));
        assertTrue(ContrastCheck.acceptable(0xAAAAAA));
        assertFalse(ContrastCheck.acceptable(0x000000));
        assertFalse(ContrastCheck.acceptable(0x0000AA));
        assertFalse(ContrastCheck.acceptable(0xFFFFFF));
        assertFalse(ContrastCheck.acceptable(0x888888));
        assertFalse(ContrastCheck.acceptable(0x909090));
        assertFalse(ContrastCheck.acceptable(0x999999));
        assertFalse(ContrastCheck.reasonEs(0x000000).isEmpty());
        assertTrue(ContrastCheck.acceptableAll(0xFF5555, 0x55FF55));
        assertFalse(ContrastCheck.acceptableAll(0xFF5555, 0x000000));
    }

    // ------------------------------------------------------------ tier math
    @Test
    void leaderChangeInheritsNoGrace() {
        TierMath.Resolution r = TierMath.resolve(NOW, 3, new TierMath.RankInfo(1, ""), true, NOW + 999, "elite", CAT);
        assertEquals(1, r.leaderTier());
        assertEquals(1, r.effectiveRankTier());
        assertEquals(NOW, r.graceUntil(), "non-zero expired marker: grace consumed");
        assertEquals("", r.selectedByRank());
    }

    @Test
    void rankThatStillCoversTheSelectionClearsGrace() {
        TierMath.Resolution r = TierMath.resolve(NOW, 3, new TierMath.RankInfo(4, "maestro"), false, NOW + 5, "elite", CAT);
        assertEquals(0L, r.graceUntil());
        assertEquals("maestro", r.selectedByRank());
        assertEquals(4, r.effectiveRankTier());
    }

    @Test
    void lapseStartsSevenDayGraceOnceThenDegrades() {
        TierMath.RankInfo none = TierMath.RankInfo.NONE;
        TierMath.Resolution first = TierMath.resolve(NOW, 3, none, false, 0L, "elite", CAT);
        assertEquals(NOW + TierMath.GRACE_SECONDS, first.graceUntil());
        assertEquals(3, first.effectiveRankTier(), "keeps rendering at the rank it was selected under");
        assertEquals(1, first.leaderTier());

        TierMath.Resolution during = TierMath.resolve(NOW + 1000, 3, none, false, first.graceUntil(), "elite", CAT);
        assertEquals(first.graceUntil(), during.graceUntil());
        assertEquals(3, during.effectiveRankTier());

        long later = NOW + TierMath.GRACE_SECONDS + 10;
        TierMath.Resolution after = TierMath.resolve(later, 3, none, false, first.graceUntil(), "elite", CAT);
        assertEquals(1, after.effectiveRankTier());
        assertEquals(first.graceUntil(), after.graceUntil(), "an expired grace is never restarted");
    }

    @Test
    void selectionNeverBackedByARankDegradesAtOnce() {
        TierMath.Resolution r = TierMath.resolve(NOW, 3, TierMath.RankInfo.NONE, false, 0L, "", CAT);
        assertEquals(1, r.effectiveRankTier());
        assertEquals(NOW, r.graceUntil());
    }

    // ------------------------------------------------------------ resolver core (offline leader)
    private static ClanRow row(String specJson, String renderJson, ClanState state, int level, int leaderTier, long grace, String selRank) {
        return new ClanRow(7L, "Rockets", "ROCKETS", "RKS", "RKS", specJson, renderJson, state, 0, 0, 0, 0L,
                level, 0L, 0, 0L, 0L, LEADER, leaderTier, grace, selRank, Recruiting.OPEN, "", 0, 0, "", 0L,
                0L, 0L, 0L, 0L, 0L, 0L, NOW - 100, 0L, 0L, 5L);
    }

    private static String premiumSpec(String status) {
        return new StoredTag(status, new TagSpec("RKS", "", "square", "aurora", "shine", ""), 0, 0, false).toJson();
    }

    @Test
    void recomputeIsIdempotentAndOnlyWritesOnChange() {
        ClanRow base = row(premiumSpec(StoredTag.APPROVED), "", ClanState.ACTIVE, 5, 3, 0L, "elite");
        ClanRow a = DefaultTierResolver.recompute(base, new TierMath.RankInfo(3, "elite"), false, NOW, CAT);
        assertNotSame(base, a, "stale/empty render is rewritten");
        TagRender rendered = TagRenderJson.fromJson(a.tagRenderJson());
        assertTrue(rendered.chat().contains("<gradient:"), rendered.chat());
        ClanRow b = DefaultTierResolver.recompute(a, new TierMath.RankInfo(3, "elite"), false, NOW + 600, CAT);
        assertSame(a, b, "second pass with the same inputs changes nothing");
    }

    @Test
    void offlineLeaderLosingRankGetsGraceThenDegrades() {
        ClanRow base = row(premiumSpec(StoredTag.APPROVED), "", ClanState.ACTIVE, 5, 3, 0L, "elite");
        ClanRow ok = DefaultTierResolver.recompute(base, new TierMath.RankInfo(3, "elite"), false, NOW, CAT);

        ClanRow lapsed = DefaultTierResolver.recompute(ok, TierMath.RankInfo.NONE, false, NOW + 3600, CAT);
        assertEquals(1, lapsed.leaderTier());
        assertEquals(NOW + 3600 + TierMath.GRACE_SECONDS, lapsed.tierGraceUntil());
        assertTrue(TagRenderJson.fromJson(lapsed.tagRenderJson()).chat().contains("<gradient:"), "still premium during grace");

        long expired = NOW + 3600 + TierMath.GRACE_SECONDS + 1;
        ClanRow degraded = DefaultTierResolver.recompute(lapsed, TierMath.RankInfo.NONE, false, expired, CAT);
        String chat = TagRenderJson.fromJson(degraded.tagRenderJson()).chat();
        assertEquals("<#55ffff>[RKS]</#55ffff>", chat, "selection kept, render degraded to the nearest allowed solid");
        assertTrue(degraded.tagSpecJson().contains("aurora"), "the stored selection is never deleted");
    }

    @Test
    void leaderChangeDegradesImmediatelyWithoutGrace() {
        ClanRow base = DefaultTierResolver.recompute(row(premiumSpec(StoredTag.APPROVED), "", ClanState.ACTIVE, 5, 3, 0L, "elite"),
                new TierMath.RankInfo(3, "elite"), false, NOW, CAT);
        ClanRow after = DefaultTierResolver.recompute(base, TierMath.RankInfo.NONE, true, NOW + 10, CAT);
        assertEquals(NOW + 10, after.tierGraceUntil());
        assertEquals("<#55ffff>[RKS]</#55ffff>", TagRenderJson.fromJson(after.tagRenderJson()).chat());
        // a later periodic pass must not hand the new leader a fresh grace
        ClanRow later = DefaultTierResolver.recompute(after, TierMath.RankInfo.NONE, false, NOW + 600, CAT);
        assertEquals(NOW + 10, later.tierGraceUntil());
        assertSame(after, later);
    }

    @Test
    void frozenPendingAndForcedStates() {
        ClanRow frozen = DefaultTierResolver.recompute(row(premiumSpec(StoredTag.APPROVED), "", ClanState.FROZEN, 5, 5, 0L, "leyenda"),
                new TierMath.RankInfo(5, "leyenda"), false, NOW, CAT);
        assertEquals("<#888888>[RKS]</#888888>", TagRenderJson.fromJson(frozen.tagRenderJson()).chat());

        ClanRow pending = DefaultTierResolver.recompute(row(premiumSpec(StoredTag.PENDING), "", ClanState.ACTIVE, 5, 5, 0L, "leyenda"),
                new TierMath.RankInfo(5, "leyenda"), false, NOW, CAT);
        TagRender p = TagRenderJson.fromJson(pending.tagRenderJson());
        assertEquals("[CLAN]", p.plain());
        assertTrue(p.chat().contains("#888888"));

        ClanRow forced = DefaultTierResolver.recompute(row(premiumSpec(StoredTag.FORCED), "", ClanState.ACTIVE, 1, 1, 0L, ""),
                TierMath.RankInfo.NONE, false, NOW, CAT);
        assertTrue(TagRenderJson.fromJson(forced.tagRenderJson()).chat().contains("<gradient:"), "staff-forced tags skip tier degradation");
    }

    @Test
    void storedTagRoundTripAndLenientParse() {
        StoredTag t = new StoredTag(StoredTag.AUTO, new TagSpec("RKS", "flame", "round", "red", "", "gold"), 6000, 6500, false);
        StoredTag back = StoredTag.parse(t.toJson());
        assertEquals(t.spec, back.spec);
        assertEquals(StoredTag.AUTO, back.status);
        assertEquals(6000, back.paidDep);
        assertEquals(6500, back.paidPrize);
        assertTrue(back.inReviewQueue());
        assertEquals(StoredTag.DEFAULT, StoredTag.parse("").status);
        assertEquals(StoredTag.DEFAULT, StoredTag.parse("{not json").status);
        assertEquals(StoredTag.DEFAULT, StoredTag.parse("[]").status);
        assertTrue(StoredTag.parse("").showsDefault());
    }

    @Test
    void defaultTagKeyCannotCollideWithUserTags() {
        assertEquals("!c12", TagDefaults.defaultKey(12));
        assertTrue(TagDefaults.isDefaultKey("!c12"));
        for (String s : new String[]{"!c12", "ab!", "!!", "R!K", "c1"}) {
            assertFalse(TagSanitizer.skeleton(s).contains("!"), "skeletons (= tag_key of real tags) never contain '!'");
        }
        assertEquals("[CLAN]", TagRenderJson.fromJson(TagDefaults.defaultRenderJson(CAT)).plain());
    }
}
