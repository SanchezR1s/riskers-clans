package com.cobblegames.clans.mission;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.week.DefaultMissionGenerator;
import com.cobblegames.clans.week.WeekCalendar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** C6: mission_pool.json extensions (labels, speciality, weights, gym PtC, pair caps, generator block). */
class MissionPoolKnobsTest {
    @TempDir Path dir;
    private static final ZoneId CL = ZoneId.of("America/Santiago");

    @AfterEach
    void reset() { MissionTexts.reset(); }

    private static ClanRow clan(long id, int level) {
        return new ClanRow(id, "n", "n", "T", "t", "{}", "{}", ClanState.ACTIVE, 0, 0, 0, 0L, level, 0L, 0, 0L, 0L, new UUID(0, 1), 0, 0L, "",
                Recruiting.OPEN, "", 0, 0, "", 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    private static JsonMissionPool.FileModel model() { return JsonMissionPool.defaults(); }

    private static String sig(List<MissionRow> rows) {
        return rows.stream().map(r -> r.slot() + ":" + r.type() + ":" + r.target() + ":" + r.pointsPerUnit()).collect(Collectors.joining(","));
    }

    // ---------------------------------------------------------------------------------------- defaults

    @Test
    void emptyExtensionsBehaveLikeTheOldCode() {
        JsonMissionPool.FileModel bare = model();
        bare.generator = null;
        bare.missions.values().forEach(e -> {
            e.shinyWeight = null; e.legendaryWeight = null; e.challengePtc = null; e.defensePtc = null; e.pairPerDay = null; e.pairPerWeek = null;
        });
        JsonMissionPool a = JsonMissionPool.of(bare), b = JsonMissionPool.of(model());
        assertEquals(MissionPool.Generator.DEFAULT, a.generator());
        assertEquals(MissionPool.Generator.DEFAULT, b.generator());
        DefaultMissionGenerator gen = new DefaultMissionGenerator();
        for (int week = 20261019; week < 20261019 + 40; week += 7) {
            for (int level : new int[]{1, 4}) {
                for (int active : new int[]{0, 3, 10, 20, 30}) {
                    assertEquals(sig(gen.generate(week, clan(1, level), active, a)), sig(gen.generate(week, clan(1, level), active, b)));
                }
            }
            assertEquals(DefaultMissionGenerator.missionSetJson(week, a), DefaultMissionGenerator.missionSetJson(week, b));
        }
        JsonMissionPool.Def shiny = a.def(MissionType.CAPTURADORES).orElseThrow();
        assertEquals(20, shiny.shinyWeight());
        assertEquals(10, shiny.legendaryWeight());
        JsonMissionPool.Def gym = a.def(MissionType.LIDERES).orElseThrow();
        assertEquals(25, gym.challengePtc());
        assertEquals(10, gym.defensePtc());
        JsonMissionPool.Def duel = a.def(MissionType.DUELISTAS).orElseThrow();
        assertEquals(2, duel.pairPerDay());
        assertEquals(3, duel.pairPerWeek());
        // the built-in speciality rule
        assertTrue(a.def(MissionType.CAPTURADORES).orElseThrow().isSpeciality());
        assertFalse(a.def(MissionType.SALVAJES).orElseThrow().isSpeciality());
        assertFalse(a.def(MissionType.EXPLORADORES).orElseThrow().isSpeciality());
        assertFalse(a.def(MissionType.GRAN_META).orElseThrow().isSpeciality());
        // names default to the enum name
        a.publish();
        assertEquals("Gran meta", MissionTexts.label(MissionType.GRAN_META));
        // no file description: the jar text mission.desc.<TIPO>, with {pts} filled from the week's row
        assertTrue(MissionTexts.description(MissionType.GRAN_META, 0).startsWith("La suma de TODOS"));
        assertTrue(MissionTexts.description(MissionType.CAPTURADORES, 2).startsWith("Captura Pokémon: 2 pts"));
        for (MissionType t : MissionType.values()) assertFalse(MissionTexts.description(t, 1).isEmpty(), t.name());
    }

    // ---------------------------------------------------------------------------------------- generator block

    @Test
    void generatorBlockChangesTheNextGeneration() {
        DefaultMissionGenerator gen = new DefaultMissionGenerator();
        JsonMissionPool.FileModel m = model();
        m.generator.specialities = 2;
        JsonMissionPool two = JsonMissionPool.of(m);
        assertEquals(1 + 2 + 1, gen.generate(20261019, clan(1, 1), 10, two).size());      // gran meta + 2 + bonus
        assertEquals(1 + 2 + 1 + 1, gen.generate(20261019, clan(1, 4), 10, two).size());  // plus the level 4 extra
        m = model();
        m.generator.bonusMissions = 0;
        assertEquals(4, gen.generate(20261019, clan(1, 1), 10, JsonMissionPool.of(m)).size());
        m = model();
        m.generator.bonusMissions = 2;
        List<MissionRow> rows = gen.generate(20261019, clan(1, 1), 10, JsonMissionPool.of(m));
        assertEquals(6, rows.size());
        assertEquals(6, rows.stream().map(MissionRow::slot).distinct().count());
        // scale: divisor and exponent, clamps
        m = model();
        m.generator.scaleExponent = 1.0;
        m.generator.scaleDivisor = 20.0;
        m.generator.minActive = 2;
        m.generator.maxActive = 40;
        MissionPool.Generator g = JsonMissionPool.of(m).generator();
        assertEquals(1.0, DefaultMissionGenerator.scale(20, g), 1e-9);
        assertEquals(0.1, DefaultMissionGenerator.scale(1, g), 1e-9);                    // clamped up to minActive 2
        assertEquals(2.0, DefaultMissionGenerator.scale(400, g), 1e-9);                  // clamped down to maxActive 40
        assertEquals(DefaultMissionGenerator.scale(7), DefaultMissionGenerator.scale(7, MissionPool.Generator.DEFAULT), 1e-12);
        // active window feeds the seeding count
        long now = 1_000_000_000L;
        var rowsM = List.of(memberSeen(now - 10 * 86_400L));
        assertEquals(1, MissionSeeding.activeMembers(rowsM, now, MissionPool.Generator.DEFAULT.activeWindowSeconds()));
        assertEquals(0, MissionSeeding.activeMembers(rowsM, now, 7 * 86_400L));
        m = model();
        m.generator.activeWindowDays = 7;
        assertEquals(7 * 86_400L, JsonMissionPool.of(m).generator().activeWindowSeconds());
    }

    private static com.cobblegames.clans.model.MemberRow memberSeen(long lastSeen) {
        return new com.cobblegames.clans.model.MemberRow(UUID.randomUUID(), 1L, ClanRole.MEMBER, 0L, lastSeen, "n", true, 0L);
    }

    @Test
    void specialityOverrideMovesATypeInOrOutOfTheRotation() {
        JsonMissionPool.FileModel m = model();
        m.missions.get("ENTRENADORES").speciality = false;
        m.missions.get("EXPLORADORES").speciality = true;
        JsonMissionPool p = JsonMissionPool.of(m);
        assertFalse(p.def(MissionType.ENTRENADORES).orElseThrow().isSpeciality());
        assertTrue(p.def(MissionType.EXPLORADORES).orElseThrow().isSpeciality());
        for (int week = 20261019; week < 20261019 + 70; week += 7) {
            var order = DefaultMissionGenerator.orderedSpecialities(week, p);
            assertTrue(order.stream().noneMatch(d -> d.type() == MissionType.ENTRENADORES));
            assertTrue(order.stream().anyMatch(d -> d.type() == MissionType.EXPLORADORES));
            assertTrue(DefaultMissionGenerator.bonusMissions(week, p).stream().noneMatch(d -> d.type() == MissionType.EXPLORADORES), "a speciality is not also a bonus");
        }
    }

    // ---------------------------------------------------------------------------------------- validation

    @Test
    void invalidValuesAreRejectedWithSpanishMessages() {
        JsonMissionPool.FileModel m = model();
        m.missions.get("DUELISTAS").pairPerDay = 5;
        m.missions.get("DUELISTAS").pairPerWeek = 3;
        assertTrue(assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(m)).getMessage().contains("pairPerDay"));
        JsonMissionPool.FileModel g = model();
        g.generator.minActive = 30;
        g.generator.maxActive = 20;
        assertTrue(assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(g)).getMessage().contains("minActive"));
        JsonMissionPool.FileModel w = model();
        w.missions.get("CAPTURADORES").shinyWeight = 0;
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(w));
        JsonMissionPool.FileModel s = model();
        s.generator.specialities = 9;
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(s));
        JsonMissionPool.FileModel e = model();
        e.generator.scaleExponent = 5.0;
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(e));
        JsonMissionPool.FileModel l = model();
        l.missions.get("CAPTURADORES").label = "x".repeat(41);
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(l));
        JsonMissionPool.FileModel sec = model();
        sec.missions.get("CAPTURADORES").description = "a" + (char) 0xA7 + "b";
        assertThrows(IllegalArgumentException.class, () -> JsonMissionPool.of(sec));
    }

    // ---------------------------------------------------------------------------------------- hot reload

    @Test
    void reloadAppliesLabelsAndGeneratorAndABadFileKeepsTheOldOnes() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        JsonMissionPool pool = new JsonMissionPool();
        cm.writeDefaultIfMissing(JsonMissionPool.FILE, JsonMissionPool.defaults());
        pool.prepare(dir).run();
        cm.register(pool);
        assertEquals("Capturadores", MissionTexts.label(MissionType.CAPTURADORES));

        JsonMissionPool.FileModel m = model();
        m.missions.get("CAPTURADORES").label = "Cazadores";
        m.missions.get("CAPTURADORES").description = "Captura Pokemon salvajes";
        m.generator.specialities = 2;
        ConfigManager.writeAtomic(dir.resolve(JsonMissionPool.FILE), ConfigManager.GSON.toJson(m));
        List<String> ok = cm.reload();
        assertFalse(ConfigManager.hasErrors(ok), ok.toString());
        assertEquals("Cazadores", MissionTexts.label(MissionType.CAPTURADORES));
        assertEquals("Captura Pokemon salvajes", MissionTexts.description(MissionType.CAPTURADORES, 2));
        assertEquals(2, pool.generator().specialities());

        m.generator.specialities = 4;
        m.missions.get("DUELISTAS").pairPerDay = 9;
        ConfigManager.writeAtomic(dir.resolve(JsonMissionPool.FILE), ConfigManager.GSON.toJson(m));
        List<String> bad = cm.reload();
        assertTrue(bad.stream().anyMatch(l -> l.startsWith("ERROR mission_pool") && l.contains("pairPerDay")), bad.toString());
        assertEquals(2, pool.generator().specialities(), "old value kept");
        assertEquals("Cazadores", MissionTexts.label(MissionType.CAPTURADORES));
    }

    // ---------------------------------------------------------------------------------------- hot path reads the pool

    private static final UUID ALICE = UUID.randomUUID(), BOB = UUID.randomUUID();

    private record Rig(LongAdderMissionSink sink, MissionCounters counters, DbClock clock) {}

    private static ClanView clanView(long id, UUID member) {
        return new ClanView(id, "Clan" + id, TagRender.EMPTY, ClanState.ACTIVE, 1, 0L, 10, 1, 0L, 0L, member, "x", Recruiting.OPEN, "",
                0, Division.BRONZE, 0, 0L, List.of(), List.of(member), 1L);
    }

    private static Rig rig(JsonMissionPool pool) {
        Map<UUID, PlayerClanView> players = new HashMap<>();
        players.put(ALICE, new PlayerClanView(ALICE, 1L, ClanRole.LEADER, TagRender.EMPTY, 1L));
        players.put(BOB, new PlayerClanView(BOB, 2L, ClanRole.MEMBER, TagRender.EMPTY, 1L));
        Map<Long, ClanView> clans = new HashMap<>();
        clans.put(1L, clanView(1L, ALICE));
        clans.put(2L, clanView(2L, BOB));
        SnapshotHolder snap = new SnapshotHolder();
        snap.publish(new ClanSnapshot(players, clans, Map.of(), List.of(), 1L, 0L, false));
        DbClock clock = new DbClock();
        clock.setOffsetForTest(LocalDateTime.of(2026, 10, 21, 12, 0).atZone(CL).toEpochSecond() * 1000L - System.currentTimeMillis());
        MissionCounters counters = new MissionCounters();
        return new Rig(new LongAdderMissionSink(snap, new SettingsHolder(), pool, new WeekCalendar(CL), clock, counters, new TokenBuckets()), counters, clock);
    }

    @Test
    void sinkReadsWeightsGymPtcAndPairCapsFromThePool() {
        Rig d = rig(JsonMissionPool.of(model()));
        assertEquals(20, d.sink().shinyWeight());
        assertEquals(10, d.sink().legendaryWeight());
        d.sink().recordGym(ALICE, BOB);
        var ev = d.counters().drainDedup(100);
        assertEquals(25L, ev.stream().filter(e -> e.player().equals(ALICE)).findFirst().orElseThrow().points());
        assertEquals(10L, ev.stream().filter(e -> e.player().equals(BOB)).findFirst().orElseThrow().points());

        JsonMissionPool.FileModel m = model();
        m.missions.get("CAPTURADORES").shinyWeight = 50;
        m.missions.get("CAPTURADORES").legendaryWeight = 7;
        m.missions.get("LIDERES").challengePtc = 40;
        m.missions.get("LIDERES").defensePtc = 4;
        m.missions.get("DUELISTAS").pairPerDay = 1;
        m.missions.get("DUELISTAS").pairPerWeek = 1;
        Rig c = rig(JsonMissionPool.of(m));
        assertEquals(50, c.sink().shinyWeight());
        assertEquals(7, c.sink().legendaryWeight());
        c.sink().recordGym(ALICE, BOB);
        var ev2 = c.counters().drainDedup(100);
        assertEquals(40L, ev2.stream().filter(e -> e.player().equals(ALICE)).findFirst().orElseThrow().points());
        assertEquals(4L, ev2.stream().filter(e -> e.player().equals(BOB)).findFirst().orElseThrow().points());
        for (int i = 0; i < 4; i++) c.sink().recordPvp(ALICE, BOB, DedupKeys.of(ALICE, BOB, UUID.randomUUID()));
        assertEquals(1, c.counters().drainDedup(100).size(), "one win per pair per week with the custom caps");
        for (int i = 0; i < 4; i++) d.sink().recordPvp(ALICE, BOB, DedupKeys.of(ALICE, BOB, UUID.randomUUID()));
        assertEquals(2, d.counters().drainDedup(100).size(), "defaults keep 2 per day");
    }

    @Test
    void aSinkImplementationWithoutOverridesKeepsTheOldWeights() {
        MissionEventSink bare = new MissionEventSink() {
            public void record(UUID p, MissionType t, long a, long k) {}
            public void recordExternal(UUID p, MissionType t, long a, long k, String s) {}
            public long unflushedClanPoints(long c, MissionType t) { return 0; }
            public long unflushedPlayerPoints(UUID p) { return 0; }
            public long droppedEvents() { return 0; }
        };
        assertEquals(CobblemonMissionHooks.SHINY_WEIGHT, bare.shinyWeight());
        assertEquals(CobblemonMissionHooks.LEGENDARY_WEIGHT, bare.legendaryWeight());
    }
}
