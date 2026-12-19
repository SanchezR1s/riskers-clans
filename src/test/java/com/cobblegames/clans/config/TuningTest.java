package com.cobblegames.clans.config;

import com.cobblegames.clans.db.DbExecutor;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** C10 tuning.json and the F3 wiring: default = old literal, hot reload changes it, a bad value is rejected with a Spanish line and the old one stays. */
class TuningTest {
    @TempDir Path dir;

    @AfterEach void reset() { Tuning.install(Tuning.DEFAULTS); }

    private ConfigManager manager() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        return cm;
    }

    private void tuningFile(String json) throws Exception { Files.writeString(dir.resolve("tuning.json"), json, StandardCharsets.UTF_8); }

    @Test
    void defaultsEqualTheLiteralsTheCodeUsedBefore() {
        Map<String, Long> old = Map.ofEntries(
                Map.entry("tier.resolveEverySeconds", 600L), Map.entry("tier.resolveFirstDelaySeconds", 45L),
                Map.entry("bank.recoveryEverySeconds", 60L), Map.entry("bank.recoveryFirstSeconds", 20L),
                Map.entry("missions.flushSeconds", 5L), Map.entry("missions.progressCoalesceSeconds", 30L),
                Map.entry("missions.releasePendingSeconds", 40L), Map.entry("missions.maxBatchDedup", 5000L), Map.entry("missions.giveUpAfter", 12L),
                Map.entry("dungeons.pollSeconds", 60L), Map.entry("dungeons.firstPollSeconds", 30L),
                Map.entry("retention.eventsHours", 24L), Map.entry("retention.auditDays", 365L),
                Map.entry("prizes.leaseSeconds", 90L), Map.entry("prizes.sweepEverySeconds", 600L), Map.entry("prizes.bootSweepSeconds", 5L),
                Map.entry("week.tickSeconds", 60L), Map.entry("week.firstTickSeconds", 20L), Map.entry("week.retryAfterFailSeconds", 300L),
                Map.entry("week.lookbackWeeks", 8L), Map.entry("week.leaseTtlSeconds", 120L),
                Map.entry("home.guardBlacklistSeconds", 30L), Map.entry("claims.sweepSeconds", 60L), Map.entry("composer.sweepSeconds", 30L), Map.entry("composer.rankRefreshSeconds", 60L), Map.entry("composer.historyDepth", 3L), Map.entry("composer.bootGraceSeconds", 300L), Map.entry("composer.scrubLoadTimeoutSeconds", 20L), Map.entry("composer.scrubMaxMinutes", 30L),
                Map.entry("membership.maintenanceEverySeconds", 600L), Map.entry("membership.maintenanceFirstSeconds", 120L));
        assertEquals(old.keySet(), Tuning.keys().keySet(), "a new knob needs its old literal listed here");
        old.forEach((k, v) -> assertEquals(v, Tuning.DEFAULTS.get(Tuning.keys().get(k)), k));
        assertEquals(60_000L, Tuning.DEFAULTS.ms(Tuning.WEEK_TICK));
        for (Tuning.Key k : Tuning.keys().values()) assertTrue(k.def() >= k.min() && k.def() <= k.max(), k.path() + " default inside its own range");
    }

    @Test
    void anEmptyOverlayChangesNothingAndTheReferenceFileIsWritten() throws Exception {
        ConfigManager cm = manager();
        List<String> r = cm.reload();
        assertFalse(ConfigManager.hasErrors(r), r.toString());
        assertTrue(r.stream().anyMatch(l -> l.startsWith("OK tuning")), r.toString());
        assertEquals(60L, Tuning.current().get(Tuning.WEEK_TICK));
        assertTrue(Files.exists(dir.resolve("tuning.json")));
        JsonObject ref = JsonParser.parseString(Files.readString(dir.resolve("tuning.defaults.json"))).getAsJsonObject();
        assertEquals(60, ref.getAsJsonObject("week").get("tickSeconds").getAsInt());
        assertSame(Tuning.current(), cm.hot().tuning(), "F1: the tuning is part of the published HotState");
    }

    @Test
    void hotReloadChangesTheValueAndReachesHotState() throws Exception {
        ConfigManager cm = manager();
        tuningFile("{\"week\": {\"tickSeconds\": 30}, \"claims\": {\"sweepSeconds\": 15}}");
        List<String> r = cm.reload();
        assertFalse(ConfigManager.hasErrors(r), r.toString());
        assertEquals(30L, Tuning.current().get(Tuning.WEEK_TICK));
        assertEquals(15L, Tuning.current().get(Tuning.CLAIMS_SWEEP));
        assertEquals(60L, Tuning.current().get(Tuning.WEEK_FIRST_TICK) * 3, "keys the owner did not write keep the jar default");
        assertEquals(30L, cm.hot().tuning().get(Tuning.WEEK_TICK));
        tuningFile("{}");   // back to the default
        cm.reload();
        assertEquals(60L, Tuning.current().get(Tuning.WEEK_TICK));
    }

    @Test
    void aBadValueRejectsTheWholeReloadWithASpanishLineAndKeepsTheOldValue() throws Exception {
        ConfigManager cm = manager();
        tuningFile("{\"week\": {\"tickSeconds\": 30}}");
        cm.reload();
        tuningFile("{\"week\": {\"tickSeconds\": 5}, \"claims\": {\"sweepSeconds\": 20}}");   // 5 < min 10
        List<String> r = cm.reload();
        assertTrue(ConfigManager.hasErrors(r));
        assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR tuning:") && l.contains("week.tickSeconds=5 fuera de rango (10..600)")), r.toString());
        assertEquals(30L, Tuning.current().get(Tuning.WEEK_TICK), "old value kept");
        assertEquals(60L, Tuning.current().get(Tuning.CLAIMS_SWEEP), "nothing of the rejected file applies");
    }

    @Test
    void wrongTypesAndInvariantsAreRejected() throws Exception {
        ConfigManager cm = manager();
        for (String bad : List.of("{\"week\": {\"tickSeconds\": \"rapido\"}}", "{\"week\": {\"tickSeconds\": 30.5}}", "{\"week\": 5}",
                "{\"missions\": {\"flushSeconds\": 30, \"releasePendingSeconds\": 20}}", "[1]", "{nope")) {
            tuningFile(bad);
            List<String> r = cm.reload();
            assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR tuning")), bad + " -> " + r);
            assertEquals(60L, Tuning.current().get(Tuning.WEEK_TICK));
        }
    }

    @Test
    void unknownKeysAreAWarningNotAnError() throws Exception {
        ConfigManager cm = manager();
        tuningFile("{\"week\": {\"tickSecods\": 30}}");
        List<String> r = cm.reload();
        assertFalse(ConfigManager.hasErrors(r), r.toString());
        assertTrue(r.stream().anyMatch(l -> l.startsWith("AVISO tuning") && l.contains("week.tickSecods")), r.toString());
    }

    @Test
    void anInvalidFileAtBootFallsBackToDefaultsInsteadOfStoppingTheNode() throws Exception {
        tuningFile("{\"week\": {\"tickSeconds\": 1}}");
        ConfigManager cm = manager();   // loadInitial must not throw
        assertEquals(60L, Tuning.current().get(Tuning.WEEK_TICK));
        assertNotNull(cm.current());
    }

    // ------------------------------------------------------------------------------------------ F3 wiring

    @Test
    void dbExecutorPeriodicRereadsThePeriodAfterEveryRunAndStops() throws Exception {
        DbExecutor ex = new DbExecutor();
        try {
            AtomicLong period = new AtomicLong(20);
            AtomicInteger runs = new AtomicInteger();
            CountDownLatch some = new CountDownLatch(5);
            var p = ex.periodic(() -> { runs.incrementAndGet(); some.countDown(); }, 0, period::get, 10, 400);
            assertTrue(some.await(3, TimeUnit.SECONDS), "fast period runs often");
            period.set(60_000);   // clamped to the max (400 ms) on the NEXT run
            Thread.sleep(500);
            int a = runs.get();
            Thread.sleep(1000);
            int b = runs.get();
            assertTrue(b - a >= 1 && b - a <= 4, "now ~one run per 400 ms, not per 20 ms: " + (b - a));
            p.stop();
            Thread.sleep(500);
            int after = runs.get();
            Thread.sleep(500);
            assertEquals(after, runs.get(), "stop cancels");
        } finally {
            ex.close();
        }
    }

    @Test
    void periodicClampsTheLiveValueIntoItsRange() {
        List<Long> seen = new ArrayList<>();
        var p = new com.cobblegames.clans.util.Periodic((r, d) -> { seen.add(d); return null; }, () -> { }, () -> 1L, 10_000L, 600_000L);
        assertEquals(10_000L, p.clamp(1));
        assertEquals(600_000L, p.clamp(Long.MAX_VALUE));
        assertEquals(30_000L, p.clamp(30_000));
    }
}
