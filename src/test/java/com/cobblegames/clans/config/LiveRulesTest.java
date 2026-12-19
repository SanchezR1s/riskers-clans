package com.cobblegames.clans.config;

import com.cobblegames.clans.compose.ClanNameComposer;
import com.cobblegames.clans.membership.ClanDirectory;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.sync.DefaultViewAssembler;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.tag.JsonTagCatalog;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagRenderer;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.tag.TierMath;
import com.cobblegames.clans.tax.TaxMath;
import com.cobblegames.clans.week.Eligibility;
import com.cobblegames.clans.week.RankingMath;
import com.cobblegames.clans.week.WeekCalendar;
import com.cobblegames.clans.week.XpMath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** C3 rest + C11: every knob (default = old behaviour, hot change, bad value rejected with a Spanish line). */
class LiveRulesTest {
    private static final ZoneId CL = ZoneId.of("America/Santiago");
    private static final TagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());

    @BeforeEach @AfterEach void reset() { LiveRules.reset(); }

    private static void set(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        LiveRules.apply(new ClanSettings(m));
    }

    private static String bad(String key, String value) { return SettingSpecs.validate(key, value, ClanSettings.defaults()); }

    // ------------------------------------------------------------------------------------------ defaults

    @Test
    void defaultsReproduceTheOldLiterals() {
        LiveRules.apply(ClanSettings.defaults());
        LiveRules.Params p = LiveRules.get();
        assertEquals(7 * 86_400L, p.tagChangeCooldownS());
        assertEquals(TierMath.GRACE_SECONDS, p.tierGraceS());
        assertEquals(TaxMath.MIN_BILLED_MEMBERS, p.taxMinBilled());
        assertEquals(TaxMath.UNPAID_DISBAND_AT, p.taxDisbandAt());
        assertEquals(TaxMath.PAUSE_COOLDOWN_SECONDS, p.taxPauseCooldownS());
        assertEquals(RankingMath.MEMBER_CAP, p.rankMemberCap());
        assertEquals(RankingMath.MIN_CLANS_PER_DIVISION, p.rankMinClans());
        assertEquals(RankingMath.WINS_FOR_PROMOTION, p.rankWinsForPromotion());
        assertEquals(WeekCalendar.CLOSE_GRACE_SECONDS, p.weekCloseDelayMin() * 60L);
        assertEquals(64, p.claimsMaxPerOwner());
        assertEquals(0, TagPolicy.levelTier(1));
        assertEquals(1, TagPolicy.levelTier(2));
        assertEquals(2, TagPolicy.levelTier(3));
        assertEquals(3, TagPolicy.levelTier(4));
        assertEquals(5, TagPolicy.levelTier(5));
        assertEquals(Division.BRONZE, RankingMath.baseDivision(2));
        assertEquals(Division.SILVER, RankingMath.baseDivision(3));
        assertEquals(Division.SILVER, DefaultViewAssembler.divisionOf(4));
        assertEquals(Division.GOLD, DefaultViewAssembler.divisionOf(5));
        assertEquals(8, ClanDirectory.pageSize());
    }

    @Test
    void everyNewKeyHasASpecWhoseDefaultIsValid() {
        for (String k : List.of("tagChangeCooldownDays", "tierGraceDays", "tagMinLen", "tagMaxLen", "nameMinLen", "nameMaxLen",
                "taxMinBilledMembers", "taxDisbandAtUnpaid", "taxPauseCooldownWeeks", "rankMemberCap", "rankNormalizeN",
                "rankMinClansPerDivision", "rankWinsForPromotion", "divisionMinLevels", "levelTags", "extraMissionFromLevel",
                "weekCloseDelayMinutes", "happyHourWindows", "streakMinDonePct", "crownDays", "claimsMaxPerOwner", "rankingPageSize",
                "directoryPageSize", "adminContributeMax", "itemRequireOnlineMode", "composerSeparator", "composerDropOrder")) {
            var spec = SettingSpecs.find(k);
            assertTrue(spec.isPresent(), k);
            assertNull(SettingSpecs.validate(k, spec.get().def(), ClanSettings.defaults()), k);
        }
    }

    @Test
    void badValuesAreRejectedWithASpanishLine() {
        for (String[] kv : new String[][] {
                {"tagMaxLen", "13"}, {"tagMaxLen", "x"}, {"tagMinLen", "6"}, {"nameMaxLen", "33"}, {"nameMinLen", "17"},
                {"taxDisbandAtUnpaid", "1"}, {"taxPauseCooldownWeeks", "0"}, {"rankMemberCap", "0"}, {"weekCloseDelayMinutes", "-1"},
                {"divisionMinLevels", "1,3"}, {"divisionMinLevels", "3,3,5"}, {"levelTags", "0,9"}, {"happyHourWindows", "SAT 20:00-18:00"},
                {"happyHourWindows", "XXX 18:00-20:00"}, {"happyHourWindows", "SAT 18:00-20:00,SAT 19:00-21:00"}, {"happyHourWindows", ""},
                {"streakMinDonePct", "101"}, {"crownDays", "0"}, {"claimsMaxPerOwner", "0"}, {"rankingPageSize", "51"},
                {"directoryPageSize", "0"}, {"adminContributeMax", "0"}, {"itemRequireOnlineMode", "quiza"},
                {"composerSeparator", "abc"}, {"composerSeparator", "<b>"}, {"composerSeparator", ""}, {"composerDropOrder", "emoji"},
                {"composerDropOrder", "emoji,emoji"}}) {
            String err = bad(kv[0], kv[1]);
            assertNotNull(err, kv[0] + "=" + kv[1]);
            assertTrue(err.contains(kv[0]), err);
        }
    }

    @Test
    void invalidRowsInTheDbKeepTheDefault() {
        set("tagMaxLen", "99", "divisionMinLevels", "5,1,3", "happyHourWindows", "basura", "composerSeparator", "zz", "composerDropOrder", "x,y",
                "taxDisbandAtUnpaid", "x");
        assertEquals(5, LiveRules.get().tagMax());
        assertArrayEquals(new int[] {1, 3, 5}, LiveRules.get().divisionMinLevels());
        assertEquals(LiveRules.DEF_HAPPY, LiveRules.get().happy().source());
        assertEquals(" ", LiveRules.get().composerSeparator());
        assertEquals(4, LiveRules.get().taxDisbandAt());
    }

    @Test
    void crossKeyTagAndNameLengthsAreChecked() {
        ClanSettings d = ClanSettings.defaults();
        assertNotNull(SettingSpecs.validate("tagMinLen", "6", d));
        assertNotNull(SettingSpecs.validate("tagMaxLen", "1", d));
        assertNotNull(SettingSpecs.validate("nameMinLen", "17", d));
        assertNull(SettingSpecs.validate("tagMaxLen", "8", d));
    }

    // ------------------------------------------------------------------------------------------ tag

    @Test
    void tagAndNameLengthsFollowSettings() {
        assertFalse(TagSanitizer.tag("ABCDEF", Set.of(), List.of()).isOk());
        set("tagMaxLen", "6");
        assertTrue(TagSanitizer.tag("ABCDEF", Set.of(), List.of()).isOk());
        set("tagMinLen", "3");
        assertFalse(TagSanitizer.tag("AB", Set.of(), List.of()).isOk());
        assertFalse(TagSanitizer.clanName("Ab", Set.of(), List.of()).isOk());
        set("nameMinLen", "2");
        assertTrue(TagSanitizer.clanName("Ab", Set.of(), List.of()).isOk());
        set("nameMaxLen", "5");
        assertFalse(TagSanitizer.clanName("Abcdefgh", Set.of(), List.of()).isOk());
        LiveRules.reset();
        assertTrue(TagSanitizer.clanName("Abcdefgh", Set.of(), List.of()).isOk());
    }

    @Test
    void tierGraceFollowsTheSetting() {
        long now = 1_800_000_000L;
        TierMath.RankInfo none = TierMath.RankInfo.NONE;
        assertEquals(now + 7 * 86_400L, TierMath.resolve(now, 3, none, false, 0L, "elite", CAT).graceUntil());
        set("tierGraceDays", "2");
        assertEquals(now + 2 * 86_400L, TierMath.resolve(now, 3, none, false, 0L, "elite", CAT).graceUntil());
        assertEquals(now + 99, TierMath.resolve(now, 3, none, false, 0L, "elite", CAT, 99).graceUntil());
    }

    // ------------------------------------------------------------------------------------------ tax

    @Test
    void taxKnobsFollowSettings() {
        ClanSettings s = ClanSettings.defaults();
        long base = s.taxBase(1), per = s.taxPerMember();
        assertEquals(base + per * 3, TaxMath.amountDue(s, 1, 1, 1));
        set("taxMinBilledMembers", "5");
        assertEquals(base + per * 5, TaxMath.amountDue(s, 1, 1, 1));
        assertEquals(base + per * 7, TaxMath.amountDue(s, 1, 7, 2), "real members above the minimum still count");
        LiveRules.reset();
        assertEquals(ClanState.FROZEN, TaxMath.stateFor(3));
        assertEquals(ClanState.DISBANDED, TaxMath.stateFor(4));
        set("taxDisbandAtUnpaid", "6");
        assertEquals(ClanState.FROZEN, TaxMath.stateFor(5));
        assertEquals(ClanState.DISBANDED, TaxMath.stateFor(6));
        assertEquals(ClanState.GRACE, TaxMath.stateFor(1));
        set("taxDisbandAtUnpaid", "2");
        assertEquals(ClanState.DISBANDED, TaxMath.stateFor(2));
        LiveRules.reset();
        long used = 1_000_000L;
        assertTrue(TaxMath.pauseAvailable(used + 12 * 7 * 86_400L, used));
        set("taxPauseCooldownWeeks", "20");
        assertFalse(TaxMath.pauseAvailable(used + 12 * 7 * 86_400L, used));
        assertTrue(TaxMath.pauseAvailable(used + 20 * 7 * 86_400L, used));
    }

    // ------------------------------------------------------------------------------------------ ranking and ladder

    @Test
    void rankingKnobsFollowSettings() {
        List<Long> pts = List.of(700L, 100L);
        assertEquals((600 + 100) / Math.sqrt(2 / 10.0), RankingMath.score(pts), 1e-9);
        set("rankMemberCap", "300");
        assertEquals((300 + 100) / Math.sqrt(2 / 10.0), RankingMath.score(pts), 1e-9);
        set("rankNormalizeN", "2");
        assertEquals((600 + 100) / Math.sqrt(2 / 2.0), RankingMath.score(pts), 1e-9);
        LiveRules.reset();
        assertEquals(Division.SILVER, RankingMath.effectiveDivision(2, 2));
        set("rankWinsForPromotion", "3");
        assertEquals(Division.BRONZE, RankingMath.effectiveDivision(2, 2));
        assertEquals(Division.SILVER, RankingMath.effectiveDivision(2, 3));
        List<RankingMath.Entry> three = new ArrayList<>();
        for (long i = 1; i <= 3; i++) three.add(new RankingMath.Entry(i, 1, 10 - i, 1, 0));
        LiveRules.reset();
        assertEquals(Set.of(Division.GOLD), RankingMath.rank(three).keySet(), "3 < 4 clans merge up through silver into gold");
        set("rankMinClansPerDivision", "3");
        assertEquals(Set.of(Division.BRONZE), RankingMath.rank(three).keySet());
    }

    @Test
    void divisionLadderAndTagLevelsFollowSettings() {
        set("divisionMinLevels", "1,2,4");
        assertEquals(Division.SILVER, DefaultViewAssembler.divisionOf(2));
        assertEquals(Division.SILVER, RankingMath.baseDivision(3));
        assertEquals(Division.GOLD, DefaultViewAssembler.divisionOf(4));
        set("levelTags", "0,2,3,4,5");
        assertEquals(2, TagPolicy.levelTier(2));
        assertEquals(5, TagPolicy.levelTier(9), "levels past the list use the last value");
        assertEquals(2, TagPolicy.effectiveTier(2, 5));
    }

    // ------------------------------------------------------------------------------------------ calendar

    @Test
    void closeDelayAndHappyWindowsFollowSettings() {
        WeekCalendar cal = new WeekCalendar(CL);
        int w = 20261019;
        long start = cal.endOf(w);
        assertEquals(start + 600, cal.closeAt(w));
        set("weekCloseDelayMinutes", "30");
        assertEquals(start + 1800, cal.closeAt(w));
        LiveRules.reset();
        long[] def = cal.happyWindows(w);
        assertEquals(4, def.length);
        assertEquals(cal.at(w, DayOfWeek.SATURDAY, 18, 0), def[0]);
        assertEquals(cal.at(w, DayOfWeek.SUNDAY, 14, 0), def[3]);
        LiveRules.HappyWindows before = LiveRules.get().happy();
        set("happyHourWindows", "FRI 20:00-21:30,SAT 10:00-12:00,SUN 23:00-24:00");
        assertNotSame(before, LiveRules.get().happy());
        long[] n = cal.happyWindows(w);
        assertEquals(6, n.length);
        assertEquals(cal.at(w, DayOfWeek.FRIDAY, 20, 0), n[0]);
        assertEquals(cal.at(w, DayOfWeek.FRIDAY, 21, 30), n[1]);
        assertEquals(cal.endOf(w), n[5], "24:00 is the next midnight");
        assertTrue(cal.isHappyHour(cal.at(w, DayOfWeek.FRIDAY, 21, 0)));
        assertFalse(cal.isHappyHour(cal.at(w, DayOfWeek.SATURDAY, 19, 0)));
        LiveRules.HappyWindows kept = LiveRules.get().happy();
        set("happyHourWindows", "FRI 20:00-21:30,SAT 10:00-12:00,SUN 23:00-24:00", "crownDays", "3");
        assertSame(kept, LiveRules.get().happy(), "an unrelated change keeps the identity the sink compares");
    }

    // ------------------------------------------------------------------------------------------ streak, crown, prizes, claims, UI

    @Test
    void streakThresholdFollowsTheSetting() {
        XpMath.MissionTally t = new XpMath.MissionTally(5, 5, 3, 4);
        assertTrue(XpMath.streakWeek(t));
        assertFalse(XpMath.streakWeek(new XpMath.MissionTally(5, 5, 2, 4)));
        set("streakMinDonePct", "50");
        assertTrue(XpMath.streakWeek(new XpMath.MissionTally(5, 5, 2, 4)));
        set("streakMinDonePct", "100");
        assertFalse(XpMath.streakWeek(t));
        assertTrue(XpMath.streakWeek(new XpMath.MissionTally(5, 5, 4, 4)));
        set("crownDays", "3");
        assertEquals(3, LiveRules.get().crownDays());
    }

    @Test
    void itemPrizesRequireOnlineModeOnlyWhenAsked() {
        ClanSettings loose = new ClanSettings(Map.of("personalGoalPtc", "0", "personalGoalMinTypes", "0", "qualifyMinPlaytimeHours", "0",
                "qualifyMinClanHours", "0", "itemMinPlaytimeHours", "0"));
        Eligibility.Inputs cracked = new Eligibility.Inputs(100L * 3600, 100L * 3600, true, Map.of(MissionType.values()[0], 1L), false);
        assertTrue(Eligibility.itemEligible(cracked, loose), "default = today: cracked players are eligible");
        set("itemRequireOnlineMode", "true");
        assertFalse(Eligibility.itemEligible(cracked, loose));
        assertTrue(Eligibility.itemEligible(new Eligibility.Inputs(100L * 3600, 100L * 3600, true, Map.of(MissionType.values()[0], 1L), true), loose));
    }

    @Test
    void uiLimitsFollowSettings() {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < 20; i++) l.add(i);
        assertEquals(8, ClanDirectory.page(l, 1).size());
        set("directoryPageSize", "5");
        assertEquals(5, ClanDirectory.page(l, 1).size());
        assertEquals(4, ClanDirectory.pages(20));
        set("rankingPageSize", "3", "adminContributeMax", "50", "claimsMaxPerOwner", "2");
        assertEquals(3, LiveRules.get().rankingPageSize());
        assertEquals(50, LiveRules.get().adminContributeMax());
        assertEquals(2, LiveRules.get().claimsMaxPerOwner());
    }

    @Test
    void settingsHolderPublishesTheRules() {
        SettingsHolder h = new SettingsHolder();
        h.publish(new ClanSettings(Map.of("crownDays", "9")));
        assertEquals(9, LiveRules.get().crownDays());
    }

    // ------------------------------------------------------------------------------------------ composer

    private static TagRender tag(String text, String emoji) {
        return TagRenderer.render(new TagSpec(text, emoji, "square", "red", "", ""), 7, ClanState.ACTIVE, CAT);
    }

    @Test
    void composerSeparatorAndDropOrderFollowSettings() {
        String leader = "<gold>BADGE</gold> Bravo";
        TagRender t = tag("PRB", "");
        var def = ClanNameComposer.compose(new ClanNameComposer.Input("Bravo", t, leader, 64));
        assertTrue(def.plain().contains(" "));
        set("composerSeparator", " | ");
        var custom = ClanNameComposer.compose(new ClanNameComposer.Input("Bravo", t, leader, 64));
        assertTrue(custom.plain().contains(" | "), custom.plain());
        set("composerSeparator", "·");
        LiveRules.reset();
        var tight = ClanNameComposer.compose(new ClanNameComposer.Input("Bravo", t, leader, 14));
        assertTrue(tight.plain().endsWith("Bravo"));
        assertTrue(tight.droppedBadge());
        set("composerDropOrder", "badge,emoji");
        var rev = ClanNameComposer.compose(new ClanNameComposer.Input("Bravo", t, leader, 14));
        assertTrue(rev.droppedBadge());
        assertTrue(rev.plain().endsWith("Bravo"));
    }
}
