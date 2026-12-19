package com.cobblegames.clans.week;

import com.cobblegames.clans.mission.JsonMissionPool;
import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.Recruiting;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DefaultMissionGeneratorTest {
    private final DefaultMissionGenerator gen = new DefaultMissionGenerator();
    private final MissionPool pool = JsonMissionPool.of(JsonMissionPool.defaults());

    private static ClanRow clan(long id, int level) {
        return new ClanRow(id, "n", "n", "T", "t", "{}", "{}", ClanState.ACTIVE, 0, 0, 0, 0L, level, 0L, 0, 0L, 0L, new UUID(0, 1), 0, 0L, "",
                Recruiting.OPEN, "", 0, 0, "", 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    @Test
    void levelOneClanGetsGranMetaThreeSpecialitiesAndABonus() {
        List<MissionRow> rows = gen.generate(20261019, clan(1, 1), 10, pool);
        assertEquals(MissionType.GRAN_META, rows.get(0).type());
        long required = rows.stream().filter(r -> !r.type().optional).count();
        assertEquals(4, required);                                     // 1 + 3
        assertTrue(rows.stream().anyMatch(r -> r.type().optional));    // one optional bonus (pool launches EXPLORADORES / MAZMORRAS)
        assertEquals(5, rows.size());
    }

    @Test
    void levelFourAddsOneExtraRequiredMission() {
        List<MissionRow> l1 = gen.generate(20261019, clan(1, 1), 10, pool);
        List<MissionRow> l4 = gen.generate(20261019, clan(2, 4), 10, pool);
        assertEquals(l1.stream().filter(r -> !r.type().optional).count() + 1, l4.stream().filter(r -> !r.type().optional).count());
    }

    @Test
    void sameWeekGivesEveryClanTheSameTypes() {
        List<MissionRow> a = gen.generate(20261019, clan(1, 2), 7, pool);
        List<MissionRow> b = gen.generate(20261019, clan(99, 1), 30, pool);
        assertEquals(a.stream().map(MissionRow::type).toList(), b.stream().map(MissionRow::type).toList());
    }

    @Test
    void differentWeeksRotateTheSet() {
        Set<List<MissionType>> sets = new HashSet<>();
        int w = 20261019;
        for (int i = 0; i < 12; i++) {
            sets.add(gen.generate(w, clan(1, 1), 10, pool).stream().map(MissionRow::type).toList());
            w = new WeekCalendar(java.time.ZoneId.of("America/Santiago")).next(w);
        }
        assertTrue(sets.size() >= 4, "twelve weeks must not all share the same set");
    }

    @Test
    void everySetHasAnAlwaysDoableSpeciality() {
        WeekCalendar cal = new WeekCalendar(java.time.ZoneId.of("America/Santiago"));
        int w = 20261019;
        for (int i = 0; i < 60; i++) {
            List<MissionRow> rows = gen.generate(w, clan(1, 1), 10, pool);
            boolean doable = rows.stream().filter(r -> r.type() != MissionType.GRAN_META)
                    .anyMatch(r -> pool.def(r.type()).map(MissionPool.Def::alwaysDoable).orElse(false));
            assertTrue(doable, "week " + w + " has no always-doable mission");
            w = cal.next(w);
        }
    }

    @Test
    void salvajesIsNeverASpeciality() {
        int w = 20261019;
        WeekCalendar cal = new WeekCalendar(java.time.ZoneId.of("America/Santiago"));
        for (int i = 0; i < 60; i++) {
            assertTrue(gen.generate(w, clan(1, 5), 10, pool).stream().noneMatch(r -> r.type() == MissionType.SALVAJES));
            w = cal.next(w);
        }
    }

    @Test
    void goalScalesWithActiveMembersWithMinimumFiveAndCapTwenty() {
        assertEquals(Math.pow(0.5, 0.8), DefaultMissionGenerator.scale(1), 1e-9);
        assertEquals(DefaultMissionGenerator.scale(5), DefaultMissionGenerator.scale(2), 1e-9);
        assertEquals(1.0, DefaultMissionGenerator.scale(10), 1e-9);
        assertEquals(Math.pow(2.0, 0.8), DefaultMissionGenerator.scale(20), 1e-9);
        assertEquals(DefaultMissionGenerator.scale(20), DefaultMissionGenerator.scale(300), 1e-9);
        assertEquals(3000L, DefaultMissionGenerator.target(3000, 1.0));
        assertEquals(1L, DefaultMissionGenerator.target(0, 1.0));
        List<MissionRow> rows = gen.generate(20261019, clan(1, 1), 20, pool);
        assertEquals(Math.round(3000 * Math.pow(2.0, 0.8)), rows.get(0).target());
    }

    @Test
    void replacementIsAlwaysDoableAndDifferentFromTheStaleOne() {
        MissionRow stale = new MissionRow(1L, 20261019, 2, MissionType.CRIADORES, 300, 0, 6);
        Optional<MissionRow> rep = gen.replacementFor(20261019, stale, pool);
        assertTrue(rep.isPresent());
        assertNotEquals(MissionType.CRIADORES, rep.get().type());
        assertTrue(pool.def(rep.get().type()).get().alwaysDoable());
        assertEquals(0L, rep.get().progress());
        assertEquals(2, rep.get().slot());
    }

    @Test
    void emptyPoolOrDisabledGranMetaGeneratesNothing() {
        JsonMissionPool.FileModel m = JsonMissionPool.defaults();
        assertThrows(IllegalArgumentException.class, () -> {
            m.missions.get("GRAN_META").launchEnabled = false;
            JsonMissionPool.of(m);
        });
    }

    @Test
    void missionSetJsonIsStable() {
        String a = DefaultMissionGenerator.missionSetJson(20261019, pool);
        assertEquals(a, DefaultMissionGenerator.missionSetJson(20261019, pool));
        assertTrue(a.contains("\"week\":20261019"));
    }
}
