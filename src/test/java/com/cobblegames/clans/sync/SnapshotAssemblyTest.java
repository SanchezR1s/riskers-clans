package com.cobblegames.clans.sync;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.SnapshotBuilder.Loaded;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotAssemblyTest {
    private static final long NOW = 10_000_000L;
    private static final String TWO_TYPES = "{\"CAPTURADORES\":200,\"ENTRENADORES\":200}";
    private final DefaultViewAssembler assembler = new DefaultViewAssembler(() -> NOW);
    private final ClanSettings settings = ClanSettings.defaults();

    private static final UUID LEADER = TestRows.uuid(1);
    private static final UUID OFFICER = TestRows.uuid(2);
    private static final UUID MEMBER = TestRows.uuid(3);

    private Loaded loaded(ClanRow row, List<MemberRow> members) {
        return new Loaded(row, members, List.of(), List.of());
    }

    // ---- DefaultViewAssembler ------------------------------------------------------------------------------------------------

    @Test
    void assembleFillsEveryField() {
        ClanRow c = TestRows.clan(7, "Los Tigres", 3, ClanState.ACTIVE, 12, LEADER);
        List<MemberRow> members = List.of(
                TestRows.member(MEMBER, 7, ClanRole.MEMBER, 300, "Zoe"),
                TestRows.member(LEADER, 7, ClanRole.LEADER, 200, "Ana"),
                TestRows.member(OFFICER, 7, ClanRole.OFFICER, 100, "Bob"));
        List<MissionRow> missions = List.of(
                new MissionRow(7, 1, 2, MissionType.ENTRENADORES, 50, 10, 3),
                new MissionRow(7, 1, 0, MissionType.GRAN_META, 1000, 250, 1));
        ClanView v = assembler.assemble(c, members, missions, 2, settings, Map.of(LEADER, "Ana"));

        assertEquals(7, v.id());
        assertEquals("Los Tigres", v.name());
        assertEquals("[T]", v.tag().plain());
        assertEquals("<red>[T]", v.tag().chat());
        assertEquals(Division.SILVER, v.division());
        assertEquals(20, v.maxSlots());                       // level 3 in the default slot table 10,15,20,25,30
        assertEquals(3, v.memberCount());
        assertEquals(List.of(LEADER, OFFICER, MEMBER), v.memberUuids());
        assertEquals("Ana", v.leaderName());
        assertEquals(2, v.rankPos());
        assertEquals(12, v.version());
        assertEquals(1500, v.bankTotal());
        assertEquals(List.of(0, 2), v.missions().stream().map(m -> m.slot()).toList());
        assertEquals(22_500 + 2_000 * 3, v.nextTax());
    }

    @Test
    void nextTaxRulesHolidayFounderSeasonAndMinimumOfThreeMembers() {
        ClanRow base = TestRows.clan(1, "A", 1, ClanState.ACTIVE, 1, LEADER);
        MemberRow m = TestRows.member(LEADER, 1, ClanRole.LEADER, 1, "Ana");
        assertEquals(10_000 + 2_000 * 3, assembler.assemble(base, List.of(m), List.of(), 1, settings, Map.of()).nextTax());

        ClanRow holiday = withTax(base, NOW + 5, 1L);
        assertEquals(0, assembler.assemble(holiday, List.of(m), List.of(), 1, settings, Map.of()).nextTax());

        ClanRow fresh = withTax(base, NOW + 14 * 86_400L, NOW - 100);   // founder season is stored in tax_holiday_until at creation
        assertEquals(0, assembler.assemble(fresh, List.of(m), List.of(), 1, settings, Map.of()).nextTax());
    }

    @Test
    void graceAndFrozenClansShowTheBillEvenInsideTheCreatedAtFounderWindow() {
        // The engine charges by clans.tax_holiday_until only. A clan created recently (created_at inside the old 2-week derived window) whose holiday
        // is over must show the projected bill, otherwise /clan impuesto says "sin impuesto" while it is being charged.
        MemberRow m = TestRows.member(LEADER, 1, ClanRole.LEADER, 1, "Ana");
        for (ClanState st : new ClanState[]{ClanState.GRACE, ClanState.FROZEN}) {
            ClanRow base = TestRows.clan(1, "A", 1, st, 1, LEADER);
            ClanRow recent = withTax(base, 0L, NOW - 100);
            assertEquals(10_000 + 2_000 * 3, assembler.assemble(recent, List.of(m), List.of(), 1, settings, Map.of()).nextTax(), st.name());
        }
    }

    private static ClanRow withTax(ClanRow c, long holidayUntil, long createdAt) {
        return new ClanRow(c.id(), c.name(), c.nameKey(), c.tagText(), c.tagKey(), c.tagSpecJson(), c.tagRenderJson(), c.state(),
                c.unpaidWeeks(), c.lastUnpaidWeek(), c.taxPaidWeek(), c.debt(), c.level(), c.xp(), c.xpAppliedWeek(), c.bankDep(), c.bankPrize(),
                c.leaderUuid(), c.leaderTier(), c.tierGraceUntil(), c.selectedByRank(), c.recruiting(), c.motto(), c.streak(), c.bestStreak(),
                c.weeklyEffect(), c.weeklyEffectUntil(), c.tagChangedAt(), c.leaderChangedAt(), c.leaderXferUntil(), c.dissolveRequestedAt(),
                holidayUntil, c.taxPauseUsedAt(), createdAt, c.frozenAt(), c.disbandedAt(), c.version());
    }

    @Test
    void malformedTagRenderNeverBreaksAssembly() {
        assertEquals(TagRender.EMPTY, DefaultViewAssembler.parseRenderUncached("not json"));
        assertEquals(TagRender.EMPTY, DefaultViewAssembler.parseRenderUncached("[1,2]"));
        TagRender r = DefaultViewAssembler.parseRenderUncached("{\"chat\":\"c\",\"nt\":\"n\",\"plano\":\"p\"}");
        assertEquals("c", r.chat());
        assertEquals("n", r.nametag());
        assertEquals("p", r.plain());
        assertEquals("", r.tab());
    }

    @Test
    void divisionByLevel() {
        assertEquals(Division.BRONZE, DefaultViewAssembler.divisionOf(1));
        assertEquals(Division.BRONZE, DefaultViewAssembler.divisionOf(2));
        assertEquals(Division.SILVER, DefaultViewAssembler.divisionOf(3));
        assertEquals(Division.SILVER, DefaultViewAssembler.divisionOf(4));
        assertEquals(Division.GOLD, DefaultViewAssembler.divisionOf(5));
    }

    // ---- SnapshotBuilder -----------------------------------------------------------------------------------------------------

    @Test
    void rankingOrdersDivisionThenLiveScoreAndLeavesFrozenClansUnranked() {
        SnapshotBuilder b = new SnapshotBuilder();
        UUID u10 = TestRows.uuid(10), u20 = TestRows.uuid(20), u30 = TestRows.uuid(30), u40 = TestRows.uuid(40);
        b.put(new Loaded(TestRows.clan(1, "Uno", 1, ClanState.ACTIVE, 1, u10), List.of(TestRows.member(u10, 1, ClanRole.LEADER, 1, "a")), List.of(),
                List.of(TestRows.weekMember(1, 1, u10, 300, TWO_TYPES))));
        b.put(new Loaded(TestRows.clan(2, "Dos", 1, ClanState.ACTIVE, 1, u20), List.of(TestRows.member(u20, 2, ClanRole.LEADER, 1, "b")), List.of(),
                List.of(TestRows.weekMember(2, 1, u20, 500, TWO_TYPES))));
        b.put(loaded(TestRows.clan(3, "Tres", 5, ClanState.ACTIVE, 1, u30), List.of(TestRows.member(u30, 3, ClanRole.LEADER, 1, "c"))));
        b.put(loaded(TestRows.clan(4, "Cuatro", 2, ClanState.FROZEN, 1, u40), List.of(TestRows.member(u40, 4, ClanRole.LEADER, 1, "d"))));

        ClanSnapshot s = b.build(assembler, settings, 99L, 5L, false);
        assertEquals(List.of(3L, 2L, 1L), s.ranking());          // GOLD first, then BRONZE by score (500 beats 300)
        assertEquals(1, s.clans().get(3L).rankPos());
        assertEquals(1, s.clans().get(2L).rankPos());
        assertEquals(2, s.clans().get(1L).rankPos());
        assertEquals(0, s.clans().get(4L).rankPos());
        assertEquals(99L, s.lastSeq());
        assertFalse(s.stale());
        assertEquals(3L, s.clanIdByNameKey().get("tres"));
        assertEquals(4, s.players().size());
        assertEquals(2L, s.playerOf(u20).orElseThrow().clanId());
        assertEquals("Dos", s.clanOf(u20).orElseThrow().name());
    }

    @Test
    void staleRowNeverRollsTheCacheBackButWeekDataStillApplies() {
        SnapshotBuilder b = new SnapshotBuilder();
        b.put(loaded(TestRows.clan(1, "Uno", 1, ClanState.ACTIVE, 5, LEADER), List.of(TestRows.member(LEADER, 1, ClanRole.LEADER, 1, "a"))));
        MissionRow m = new MissionRow(1, 1, 0, MissionType.GRAN_META, 100, 40, 1);
        boolean changed = b.put(new Loaded(TestRows.clan(1, "Viejo", 1, ClanState.ACTIVE, 4, LEADER), List.of(), List.of(m), List.of()));
        assertTrue(changed);
        assertEquals(5, b.versionOf(1));
        assertEquals("Uno", b.get(1).row().name());
        assertEquals(1, b.get(1).members().size());
        assertEquals(40, b.get(1).missions().get(0).progress());
    }

    @Test
    void identicalReloadIsNotAChangeAndDisbandedClansDisappear() {
        SnapshotBuilder b = new SnapshotBuilder();
        Loaded l = loaded(TestRows.clan(1, "Uno", 1, ClanState.ACTIVE, 1, LEADER), List.of(TestRows.member(LEADER, 1, ClanRole.LEADER, 1, "a")));
        assertTrue(b.put(l));
        assertFalse(b.put(l));
        assertEquals(-1, b.versionOf(2));
        assertNull(b.get(2));
        assertTrue(b.put(loaded(TestRows.clan(1, "Uno", 1, ClanState.DISBANDED, 2, LEADER), List.of())));
        assertEquals(0, b.size());
        assertFalse(b.remove(1));
        assertTrue(b.build(assembler, settings, 0, 0, true).players().isEmpty());
    }

    @Test
    void weekDataUpdateOnlyTouchesCachedClans() {
        SnapshotBuilder b = new SnapshotBuilder();
        assertFalse(b.putWeekData(9, List.of(), List.of()));
        b.put(loaded(TestRows.clan(9, "Nueve", 1, ClanState.ACTIVE, 1, LEADER), List.of(TestRows.member(LEADER, 9, ClanRole.LEADER, 1, "a"))));
        assertFalse(b.putWeekData(9, List.of(), List.of()));
        assertTrue(b.putWeekData(9, List.of(new MissionRow(9, 1, 0, MissionType.GRAN_META, 10, 1, 1)), List.of()));
        ClanView v = b.build(assembler, settings, 0, 0, false).clans().get(9L);
        assertNotNull(v);
        assertEquals(1, v.missions().size());
    }

    @Test
    void playerListedInTwoClansResolvesToTheNewerClanVersion() {
        SnapshotBuilder b = new SnapshotBuilder();
        b.put(loaded(TestRows.clan(1, "Uno", 1, ClanState.ACTIVE, 3, LEADER), List.of(TestRows.member(MEMBER, 1, ClanRole.MEMBER, 1, "z"))));
        b.put(loaded(TestRows.clan(2, "Dos", 1, ClanState.ACTIVE, 8, OFFICER), List.of(TestRows.member(MEMBER, 2, ClanRole.MEMBER, 1, "z"))));
        assertEquals(2L, b.build(assembler, settings, 0, 0, false).playerOf(MEMBER).orElseThrow().clanId());
    }
}
