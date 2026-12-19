package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.LayeredJson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** C7 announcements.json: defaults fire exactly when the old enum did; disable, add, move, reject. */
class AnnouncementsConfigTest {
    private static final ZoneId CL = ZoneId.of("America/Santiago");
    private final WeekCalendar cal = new WeekCalendar(CL);
    @TempDir Path dir;

    private static long at(int d, int h, int m, int s) { return LocalDateTime.of(2026, 10, d, h, m, s).atZone(CL).toEpochSecond(); }

    private static AnnouncementsConfig merged(String overlay) {
        return AnnouncementsConfig.parse(LayeredJson.merge(AnnouncementsConfig.defaults().toJson(), JsonParser.parseString(overlay).getAsJsonObject()));
    }

    private List<String> dueIds(AnnouncementsConfig c, long now, Set<String> fired) {
        List<String> ids = new ArrayList<>();
        for (var e : DefaultWeeklyAnnouncer.due(c, cal, now, cal.weekIdOf(now), fired)) ids.add(e.id());
        return ids;
    }

    @Test
    void defaultsFireAtTheSameInstantsAsTheOldEnum() {
        AnnouncementsConfig d = AnnouncementsConfig.defaults();
        assertEquals(600, d.windowSeconds());
        assertEquals(30, d.checkSeconds());
        assertEquals(3, d.topPerDivision());
        // week of Mon 2026-10-19: Wed 21, Fri 23, Sat 24, Sun 25
        assertEquals(List.of("wed_partial"), dueIds(d, at(21, 20, 0, 0), new HashSet<>()));
        assertEquals(List.of("fri_goal"), dueIds(d, at(23, 20, 0, 0), new HashSet<>()));
        Set<String> friFired = new HashSet<>(dueIds(d, at(23, 20, 0, 0), new HashSet<>()).stream().map(i -> cal.weekIdOf(at(23, 20, 0, 0)) + ":" + i).toList());
        assertEquals(List.of("fri_tax"), dueIds(d, at(23, 20, 2, 0), friFired), "fri_goal already fired at 20:00");
        assertEquals(List.of("sat_tax"), dueIds(d, at(24, 18, 0, 0), new HashSet<>()));
        assertEquals(List.of("sun_tax"), dueIds(d, at(25, 18, 0, 0), new HashSet<>()));
        assertEquals(List.of("sun_final"), dueIds(d, at(25, 20, 0, 0), new HashSet<>()));
        assertEquals(List.of(), dueIds(d, at(21, 19, 59, 59), new HashSet<>()), "before");
        assertEquals(List.of(), dueIds(d, at(21, 20, 10, 0), new HashSet<>()), "after the 10 minute window");
        assertEquals(List.of("wed_partial"), dueIds(d, at(21, 20, 9, 59), new HashSet<>()));
        assertEquals("clan_leaders", d.events().get("fri_tax").audience());
        assertEquals("gold", d.events().get("wed_partial").style());
        assertEquals("aqua", d.events().get("sun_final").style());
        assertTrue(d.happy().enabled());
        assertEquals("light_purple", d.happy().style());
    }

    @Test
    void eachEventFiresOncePerWeek() {
        AnnouncementsConfig d = AnnouncementsConfig.defaults();
        Set<String> fired = new HashSet<>();
        assertEquals(1, dueIds(d, at(21, 20, 0, 5), fired).size());
        assertEquals(0, dueIds(d, at(21, 20, 0, 35), fired).size(), "the next 30 s check does not repeat it");
    }

    @Test
    void disablingAnEventSuppressesItAndTheOthersStayOn() {
        AnnouncementsConfig c = merged("{\"events\": {\"fri_tax\": {\"enabled\": false}}}");
        assertFalse(c.events().get("fri_tax").enabled());
        assertEquals("tax", c.events().get("fri_tax").kind(), "a partial overlay keeps the other keys of the event");
        assertEquals(List.of("fri_goal"), dueIds(c, at(23, 20, 2, 0), new HashSet<>()), "only the goal reminder is still inside its window");
        assertEquals(List.of("fri_goal"), dueIds(c, at(23, 20, 0, 0), new HashSet<>()));
    }

    @Test
    void aNewIdFiresOnceAtItsOwnTimeAndAMovedTimeFollowsTheFile() {
        AnnouncementsConfig c = merged("{\"events\": {\"lun_aviso\": {\"kind\": \"text\", \"day\": \"MON\", \"time\": \"09:30\", \"audience\": \"broadcast\","
                + " \"messageKey\": \"week.goal_reminder\", \"style\": \"#ff8800\"}, \"sun_final\": {\"time\": \"19:15\"}}, \"topPerDivision\": 5}");
        Set<String> fired = new HashSet<>();
        assertEquals(List.of("lun_aviso"), dueIds(c, at(19, 9, 30, 0), fired));
        assertEquals(List.of(), dueIds(c, at(19, 9, 31, 0), fired));
        assertEquals(List.of("sun_final"), dueIds(c, at(25, 19, 15, 0), new HashSet<>()));
        assertEquals(List.of(), dueIds(c, at(25, 20, 0, 0), new HashSet<>()), "the old 20:00 slot is gone");
        assertEquals(5, c.topPerDivision());
        assertEquals("#ff8800", c.events().get("lun_aviso").style());
        assertEquals(DayOfWeek.MONDAY, c.events().get("lun_aviso").day());
    }

    @Test
    void badValuesAreRejectedWithSpanishLines() {
        for (String bad : List.of(
                "{\"events\": {\"x\": {\"kind\": \"text\", \"day\": \"FUNDAY\", \"time\": \"10:00\", \"messageKey\": \"week.goal_reminder\"}}}",
                "{\"events\": {\"x\": {\"kind\": \"text\", \"day\": \"MON\", \"time\": \"25:00\", \"messageKey\": \"week.goal_reminder\"}}}",
                "{\"events\": {\"x\": {\"kind\": \"text\", \"day\": \"MON\", \"time\": \"10:00\"}}}",
                "{\"events\": {\"x\": {\"kind\": \"text\", \"day\": \"MON\", \"time\": \"10:00\", \"messageKey\": \"no.existe.jamas\"}}}",
                "{\"events\": {\"fri_tax\": {\"audience\": \"todos\"}}}",
                "{\"events\": {\"fri_tax\": {\"style\": \"verde fosforito\"}}}",
                "{\"events\": {\"fri_tax\": {\"kind\": \"magia\"}}}",
                "{\"events\": {\"BAD ID\": {\"kind\": \"goal\", \"day\": \"MON\", \"time\": \"10:00\"}}}",
                "{\"checkSeconds\": 400}", "{\"windowSeconds\": 30}", "{\"windowSeconds\": 60, \"checkSeconds\": 60}", "{\"topPerDivision\": 0}")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> merged(bad), bad);
            assertFalse(e.getMessage().isBlank());
        }
    }

    @Test
    void tooManyEventsAreRejected() {
        StringBuilder sb = new StringBuilder("{\"events\": {");
        for (int i = 0; i < 40; i++) sb.append(i == 0 ? "" : ",").append("\"e").append(i).append("\": {\"kind\": \"goal\", \"day\": \"MON\", \"time\": \"10:00\"}");
        sb.append("}}");
        assertThrows(IllegalArgumentException.class, () -> merged(sb.toString()));
    }

    @Test
    void reloadParticipantSwapsOnlyWhenValidAndKeepsTheOldConfigOtherwise() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        AtomicReference<AnnouncementsConfig> live = new AtomicReference<>(AnnouncementsConfig.defaults());
        cm.register(new AnnouncementsConfig.File(live::set));
        Files.writeString(dir.resolve("announcements.json"), "{\"events\": {\"sat_tax\": {\"time\": \"17:00\"}}}", StandardCharsets.UTF_8);
        List<String> ok = cm.reload();
        assertFalse(ConfigManager.hasErrors(ok), ok.toString());
        assertEquals(17, live.get().events().get("sat_tax").hour());
        JsonObject ref = JsonParser.parseString(Files.readString(dir.resolve("announcements.defaults.json"))).getAsJsonObject();
        assertEquals(6, ref.getAsJsonObject("events").size());

        Files.writeString(dir.resolve("announcements.json"), "{\"events\": {\"sat_tax\": {\"time\": \"99:99\"}}}", StandardCharsets.UTF_8);
        List<String> bad = cm.reload();
        assertTrue(bad.stream().anyMatch(l -> l.startsWith("ERROR announcements:") && l.contains("sat_tax")), bad.toString());
        assertEquals(17, live.get().events().get("sat_tax").hour(), "old value kept");
    }
}
