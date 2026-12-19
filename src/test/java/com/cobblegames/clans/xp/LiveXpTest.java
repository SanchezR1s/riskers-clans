package com.cobblegames.clans.xp;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.SettingSpecs;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.week.XpMath;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Pure parts of the real-time clan XP: ledger math, version parse, gate, settings, Monday computation. */
class LiveXpTest {
    private static NodeRow node(String n, String v) { return new NodeRow(n, v, 3, "", 0L); }

    @Test
    void versionParseAndCompare() {
        assertTrue(LiveXp.atLeast("0.1.6", "0.1.6"));
        assertTrue(LiveXp.atLeast("0.1.10", "0.1.6"));
        assertTrue(LiveXp.atLeast("0.2", "0.1.6"));
        assertTrue(LiveXp.atLeast("1.0.0", "0.1.6"));
        assertFalse(LiveXp.atLeast("0.1.5", "0.1.6"));
        assertFalse(LiveXp.atLeast("0.1.6-dev", "0.1.6"));          // a suffix is lower than the plain release of equal numbers
        assertTrue(LiveXp.atLeast("0.1.7-dev", "0.1.6"));
        assertTrue(LiveXp.atLeast("0.1.6", "0.1.6-dev"));
        assertFalse(LiveXp.atLeast("garbage", "0.1.6"));
        assertFalse(LiveXp.atLeast("", "0.1.6"));
        assertFalse(LiveXp.atLeast(null, "0.1.6"));
        assertFalse(LiveXp.atLeast("0.1.6", "oops"));
        assertNull(LiveXp.parseVersion("..1"));
        assertArrayEquals(new long[] {0, 1, 10}, LiveXp.parseVersion("0.1.10-SNAPSHOT"));
    }

    private static LiveXp.Cfg cfg(boolean on, String nodes) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("xpLiveEnabled", Boolean.toString(on));
        if (nodes != null) m.put("xpLiveFullNodes", nodes);
        return LiveXp.cfg(new ClanSettings(m));
    }

    @Test
    void gateOnlyChecksListedFullNodesAndStaleOrMissingBlocks() {
        List<NodeRow> ok = List.of(node("survival", "0.1.6"), node("survival2", "0.1.6"), node("lobby", "0.1.5"));
        assertTrue(LiveXp.gate(cfg(true, null), ok).effective());                                        // display node on 0.1.5 is irrelevant
        assertFalse(LiveXp.gate(cfg(false, null), ok).effective());                                      // flag off
        assertTrue(LiveXp.gate(cfg(false, null), ok).open());
        assertFalse(LiveXp.gate(cfg(true, null), List.of(node("survival", "0.1.6"), node("survival2", "0.1.5"))).open());   // old FULL node
        LiveXp.Gate missing = LiveXp.gate(cfg(true, null), List.of(node("survival", "0.1.6")));
        assertFalse(missing.open());
        assertTrue(missing.reason().contains("survival2"));
        assertFalse(LiveXp.gate(cfg(true, null), List.of(node("survival", "0.1.6"), node("survival2", "weird"))).open());
        assertTrue(LiveXp.gate(cfg(true, "survival"), List.of(node("survival", "0.1.6"))).effective());  // owner removed survival2 from the list
        assertFalse(LiveXp.gate(cfg(true, " , "), ok).open());                                           // empty list never opens
    }

    @Test
    void ledgerRoundTripAndDeltaOnlyGrows() {
        LiveXp.Ledger empty = LiveXp.parse(new JsonObject());
        assertEquals(0L, empty.t());
        LiveXp.Delta d = LiveXp.delta(empty, List.of("GRAN_META", "CAPTURADORES", "CAPTURADORES"), Map.of("a", 300L, "b", 700L), 150);
        assertEquals(2 * 150 + 1000, d.total());
        LiveXp.Ledger l1 = LiveXp.merge(empty, d);
        JsonObject root = new JsonObject();
        root.add("liveXp", l1.toJson());
        LiveXp.Ledger back = LiveXp.parse(JsonParser.parseString(root.toString()).getAsJsonObject());
        assertEquals(l1.t(), back.t());
        assertEquals(l1.m(), back.m());
        assertEquals(l1.p(), back.p());
        // nothing owed twice; a member only grows; a lowered want never produces a negative delta
        assertTrue(LiveXp.delta(back, List.of("GRAN_META"), Map.of("a", 300L, "b", 200L), 150).isEmpty());
        LiveXp.Delta grow = LiveXp.delta(back, List.of(), Map.of("a", 350L), 150);
        assertEquals(50L, grow.total());
        // the credited mission value is frozen: a different xpPerMission later does not re-credit
        assertTrue(LiveXp.delta(back, List.of("GRAN_META"), Map.of(), 999).isEmpty());
        assertTrue(LiveXp.delta(empty, List.of("GRAN_META"), Map.of(), 0).isEmpty());                  // xpPerMission 0 = nothing
    }

    @Test
    void malformedLedgerReadsAsEmpty() {
        assertEquals(LiveXp.Ledger.EMPTY.t(), LiveXp.parse(JsonParser.parseString("{\"liveXp\":5}").getAsJsonObject()).t());
        assertEquals(0L, LiveXp.parse(JsonParser.parseString("{\"liveXp\":{\"t\":\"x\",\"m\":3}}").getAsJsonObject()).t());
        assertTrue(LiveXp.parse(JsonParser.parseString("{\"liveXp\":{\"t\":50,\"revoked\":true}}").getAsJsonObject()).revoked());
        assertEquals(0L, LiveXp.parse(JsonParser.parseString("{\"liveXp\":{\"t\":50,\"revoked\":true}}").getAsJsonObject()).effectiveT());
    }

    @Test
    void sevenNewSettingsHaveSafeDefaultsAndBounds() {
        Map<String, String> d = SettingSpecs.defaults();
        assertEquals("false", d.get("xpLiveEnabled"));
        assertEquals("survival,survival2", d.get("xpLiveFullNodes"));
        assertEquals("300", d.get("xpLiveSweepSec"));
        assertEquals("1800", d.get("xpLiveFullPassSec"));
        assertEquals("10", d.get("xpLiveMinGapSec"));
        assertEquals("0.1.6", d.get("xpLiveMinVersion"));
        assertEquals("false", d.get("lideresHookLive"));
        ClanSettings cur = ClanSettings.defaults();
        assertNull(SettingSpecs.validate("xpLiveEnabled", "true", cur));
        assertNotNull(SettingSpecs.validate("xpLiveEnabled", "yes", cur));
        assertNotNull(SettingSpecs.validate("xpLiveSweepSec", "29", cur));
        assertNull(SettingSpecs.validate("xpLiveSweepSec", "30", cur));
        assertNotNull(SettingSpecs.validate("xpLiveSweepSec", "3601", cur));
        assertNotNull(SettingSpecs.validate("xpLiveFullPassSec", "299", cur));
        assertNotNull(SettingSpecs.validate("xpLiveMinGapSec", "601", cur));
        assertNotNull(SettingSpecs.validate("xpLiveMinVersion", "latest", cur));
        assertNull(SettingSpecs.validate("xpLiveMinVersion", "0.1.7", cur));
        assertNotNull(SettingSpecs.validate("xpLiveFullNodes", "", cur));
        assertNotNull(SettingSpecs.validate("xpLiveFullNodes", "survival,bad node!", cur));
        assertNull(SettingSpecs.validate("xpLiveFullNodes", "survival, survival2", cur));
        assertNull(SettingSpecs.validate("lideresHookLive", "true", cur));
        // a settings map carrying the new keys loads on the ClanSettings shape 0.1.5 uses (unknown keys live in raw, never rejected)
        ClanSettings loaded = new ClanSettings(Map.of("xpLiveEnabled", "true", "xpLiveFullNodes", "a,b"));
        assertEquals("true", loaded.raw().get("xpLiveEnabled"));
        assertTrue(LiveXp.cfg(loaded).enabled());
        assertEquals(List.of("a", "b"), LiveXp.cfg(loaded).fullNodes());
    }

    // ------------------------------------------------------------------ XpMath.mondayXp

    private static List<MissionRow> missions(boolean captDone) {
        return List.of(new MissionRow(1, 1, 0, MissionType.GRAN_META, 100, 100, 0), new MissionRow(1, 1, 1, MissionType.CAPTURADORES, 50, captDone ? 50 : 10, 2),
                new MissionRow(1, 1, 2, MissionType.ENTRENADORES, 50, 50, 3), new MissionRow(1, 1, 3, MissionType.CRIADORES, 50, 10, 6));
    }

    private static LiveXp.Ledger ledger(long t, Map<String, Long> m, Map<String, Long> p) { return new LiveXp.Ledger(t, m, p, false); }

    @Test
    void mondayEqualsWeeklyMinusLiveForAnySplit_andNoLedgerEqualsTheOldFormula() {
        ClanSettings s = ClanSettings.defaults();
        List<MissionRow> ms = missions(true);
        XpMath.MissionTally t = XpMath.tally(ms);
        long old = XpMath.weeklyXp(s, 900, t, 1, true, 2);
        // no ledger: exactly the old formula, L = 0
        XpMath.Monday none = XpMath.mondayXp(s, 900, Map.of("a", 300L, "b", 300L, "c", 300L), LiveXp.Ledger.EMPTY, 0L, ms, t, 1, true, 2);
        assertEquals(old, none.total());
        assertEquals(old, none.monday());
        assertEquals(0L, none.live());
        // any split of the same data: monday = old - L (multiplier on the whole base, topped up on Monday)
        for (long l : new long[] {0L, 150L, 450L, 900L, 1350L}) {
            LiveXp.Ledger led = ledger(l, Map.of("GRAN_META", 150L, "CAPTURADORES", 150L, "ENTRENADORES", 150L), Map.of("a", 300L, "b", 300L, "c", 300L));
            long ledT = led.t() == 0 ? 0 : 1350L;
            XpMath.Monday mx = XpMath.mondayXp(s, 900, Map.of("a", 300L, "b", 300L, "c", 300L), ledger(ledT, led.m(), led.p()), 0L, ms, t, 1, true, 2);
            assertEquals(old, mx.total());
            assertEquals(old - ledT, mx.monday());
        }
    }

    @Test
    void leaverKeepsLiveAmount_missionFrozen_loweredSettingsNeverNegative() {
        ClanSettings s = new ClanSettings(Map.of("xpPerMission", "10"));      // lowered after the credit
        List<MissionRow> ms = missions(false);                               // CAPTURADORES credited, then no longer complete
        XpMath.MissionTally t = XpMath.tally(ms);
        // 'c' left the clan: closeValue 0 but 300 credited live
        LiveXp.Ledger led = ledger(1350L, Map.of("GRAN_META", 150L, "CAPTURADORES", 150L, "ENTRENADORES", 150L), Map.of("a", 300L, "b", 300L, "c", 300L));
        XpMath.Monday mx = XpMath.mondayXp(s, 600, Map.of("a", 300L, "b", 300L, "c", 0L), led, 0L, ms, t, 0, false, 0);
        assertEquals(1350L, mx.total());                                       // 900 ptc + 450 frozen missions, no multiplier
        assertEquals(0L, mx.monday());                                         // exactly what was credited: nothing more, never negative
        // rank-only clan (no live component but a ledger of zero + rank bonus)
        XpMath.Monday rank = XpMath.mondayXp(ClanSettings.defaults(), 0, Map.of(), LiveXp.Ledger.EMPTY, 0L, List.of(), XpMath.tally(List.of()), 1, false, 0);
        assertEquals(600L, rank.monday());
    }

    @Test
    void auditLedgerLargerThanAWipedJsonStillPreventsADoublePay() {
        ClanSettings s = ClanSettings.defaults();
        List<MissionRow> ms = missions(true);
        XpMath.MissionTally t = XpMath.tally(ms);
        long old = XpMath.weeklyXp(s, 900, t, 0, false, 0);
        // result_json.liveXp was clobbered (empty) but the audit rows say 1350 were paid
        XpMath.Monday mx = XpMath.mondayXp(s, 900, Map.of("a", 300L, "b", 300L, "c", 300L), LiveXp.Ledger.EMPTY, 1350L, ms, t, 0, false, 0);
        assertEquals(old, mx.total());
        assertEquals(old - 1350L, mx.monday());
        assertEquals(1350L, mx.live());
        // a revoked ledger is ignored altogether
        XpMath.Monday rev = XpMath.mondayXp(s, 900, Map.of("a", 300L, "b", 300L, "c", 300L), new LiveXp.Ledger(1350, Map.of(), Map.of(), true), 1350L, ms, t, 0, false, 0);
        assertEquals(old, rev.monday());
        assertEquals(0L, rev.live());
    }

    // ------------------------------------------------------------------ text variants chosen at render time

    @Test
    void textVariantsFollowTheEffectiveState() {
        LiveXpState.reset();
        try {
            assertFalse(com.cobblegames.clans.membership.MembershipMessages.line("view.level_next", "xp", 1, "costo", 2).contains("AL INSTANTE"));
            LiveXpState.set(true, "");
            String live = com.cobblegames.clans.membership.MembershipMessages.line("view.level_next", "xp", 1, "costo", 2);
            assertTrue(live.contains("AL INSTANTE"), live);
            assertTrue(com.cobblegames.clans.membership.MembershipMessages.line("help.line.11").contains("al instante"));
            LiveXpState.set(false, "compuerta");
            assertFalse(com.cobblegames.clans.membership.MembershipMessages.line("view.level_next", "xp", 1, "costo", 2).contains("AL INSTANTE"));
            // menus: K renders K.live only in live mode, and every default .live key has a base key
            Map<String, String> texts = Map.of("a", "base", "a.live", "vivo");
            assertEquals("base", com.cobblegames.clans.menus.MenuRenderer.render("{{t:a}}", texts, ClanSettings.defaults(), false));
            assertEquals("vivo", com.cobblegames.clans.menus.MenuRenderer.render("{{t:a}}", texts, ClanSettings.defaults(), true));
            assertEquals("base", com.cobblegames.clans.menus.MenuRenderer.render("{{t:a}}", Map.of("a", "base"), ClanSettings.defaults(), true));
            for (String k : com.cobblegames.clans.menus.MenuTemplates.defaults().keySet()) {
                if (k.endsWith(".live")) assertTrue(com.cobblegames.clans.menus.MenuTemplates.defaults().containsKey(k.substring(0, k.length() - 5)), k);
            }
            for (var e : com.cobblegames.clans.menus.MenuTemplates.templates().entrySet()) {
                // the whole menu set renders in both modes with the jar defaults
                com.cobblegames.clans.menus.MenuRenderer.render(e.getValue(), com.cobblegames.clans.menus.MenuTemplates.defaults(), ClanSettings.defaults(), true);
            }
        } catch (com.cobblegames.clans.menus.MenuRenderer.RenderException e) {
            fail(e);
        } finally {
            LiveXpState.reset();
        }
    }

    @Test
    void lideresTextFollowsLideresHookLive() {
        LiveXpState.reset();
        String old = com.cobblegames.clans.mission.MissionTexts.description(MissionType.LIDERES, 25);
        assertTrue(old.startsWith("Gánale"), old);
        LiveXpState.setLideresHookLive(true);
        String now = com.cobblegames.clans.mission.MissionTexts.description(MissionType.LIDERES, 25);
        assertTrue(now.startsWith("Reta a un líder") && now.contains("25 pts"), now);
        LiveXpState.reset();
    }

    @Test
    void mondayWithoutPtcMembersFallsBackToTheCloseTotal() {
        // S2 ran on a 0.1.5 node (no ptcMembers) after some live credit: the close total must still be paid for members without live credit
        ClanSettings s = ClanSettings.defaults();
        List<MissionRow> ms = missions(true);
        XpMath.MissionTally t = XpMath.tally(ms);
        long old = XpMath.weeklyXp(s, 900, t, 0, false, 0);
        LiveXp.Ledger led = ledger(150L, Map.of("GRAN_META", 150L), Map.of());
        XpMath.Monday mx = XpMath.mondayXp(s, 900, Map.of(), led, 0L, ms, t, 0, false, 0);
        assertEquals(old, mx.total());
        assertEquals(old - 150L, mx.monday());
        // live PtC larger than the close total (a stale close value) is never shrunk
        XpMath.Monday big = XpMath.mondayXp(s, 100, Map.of(), ledger(450L, Map.of(), Map.of("a", 300L, "b", 150L)), 0L, ms, t, 0, false, 0);
        assertTrue(big.total() >= 450L, big.toString());
    }

    @Test
    void timingSettingsAreConfigurableClampedAndDefaultSafely() {
        LiveXp.Cfg d = LiveXp.cfg(new ClanSettings(Map.of()));
        assertEquals(30, d.gateTickSec());
        assertEquals(60, d.gateCacheSec());
        assertEquals(10, d.batchSize());
        assertEquals(100, d.batchPauseMs());
        assertEquals(20, d.firstSweepSec());
        LiveXp.Cfg c = LiveXp.cfg(new ClanSettings(Map.of("xpLiveGateTickSec", "1", "xpLiveGateCacheSec", "99999", "xpLiveBatchSize", "500",
                "xpLiveBatchPauseMs", "0", "xpLiveFirstSweepSec", "0")));
        assertEquals(5, c.gateTickSec());
        assertEquals(600, c.gateCacheSec());
        assertEquals(100, c.batchSize());
        assertEquals(0, c.batchPauseMs());          // 0 is a legal pause
        assertEquals(0, c.firstSweepSec());
        ClanSettings cur = ClanSettings.defaults();
        for (String k : new String[] {"xpLiveGateTickSec", "xpLiveGateCacheSec", "xpLiveBatchSize", "xpLiveBatchPauseMs", "xpLiveFirstSweepSec"}) {
            assertNull(SettingSpecs.validate(k, "20", cur), k);
            assertNotNull(SettingSpecs.validate(k, "999999", cur), k);
        }
    }

    @Test
    void helpListsClanBaseEvenWhenHelpLine11IsMissing() {
        LiveXpState.reset();
        assertTrue(com.cobblegames.clans.membership.MembershipMessages.has("help.line.12"));
        assertTrue(com.cobblegames.clans.membership.MembershipMessages.plain("help.line.12").contains("/clan base"));
        assertFalse(com.cobblegames.clans.membership.MembershipMessages.has("help.line.11"));   // the gap the help loop must step over
    }
}
