package com.cobblegames.clans.config;

import com.cobblegames.clans.command.MenusConfig;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.membership.MembershipRules;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.util.Periodic;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** F1-F4, C1 (messages overlay), C3 (membership rules) and C8 (menus.json) without a server. */
class HotConfigTest {
    @TempDir Path dir;

    private ConfigManager manager() throws IOException {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        return cm;
    }

    // ------------------------------------------------------------------------------------------ F1

    @Test
    void reloadReportsOneLinePerFileAndSwapsTogether() throws Exception {
        ConfigManager cm = manager();
        AtomicInteger swapped = new AtomicInteger();
        cm.register(new ReloadParticipant() {
            public String name() { return "uno"; }
            public Runnable prepare(Path d) { return swapped::incrementAndGet; }
        });
        List<String> r = cm.reload();
        assertTrue(r.contains("OK config.json"), r.toString());
        assertTrue(r.contains("OK uno"), r.toString());
        assertEquals(1, swapped.get());
        assertFalse(ConfigManager.hasErrors(r));
    }

    @Test
    void badParticipantRejectsEverythingAndKeepsOldState() throws Exception {
        ConfigManager cm = manager();
        AtomicInteger swapped = new AtomicInteger();
        ClansConfig before = cm.current();
        cm.register(new ReloadParticipant() {
            public String name() { return "bueno"; }
            public Runnable prepare(Path d) { return swapped::incrementAndGet; }
        });
        cm.register(new ReloadParticipant() {
            public String name() { return "malo"; }
            public Runnable prepare(Path d) { throw new IllegalStateException("roto"); }
        });
        List<String> r = cm.reload();
        assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR malo: roto")), r.toString());
        assertEquals(0, swapped.get(), "nothing is swapped when any file fails");
        assertSame(before, cm.current());
    }

    @Test
    void badConfigJsonStillReportsTheOtherFiles() throws Exception {
        ConfigManager cm = manager();
        cm.register(new ReloadParticipant() {
            public String name() { return "badwords"; }
            public Runnable prepare(Path d) { ConfigManager.note("OK badwords: 3 reglas"); return () -> { }; }
        });
        Files.writeString(dir.resolve("config.json"), "{ esto no es json");
        List<String> r = cm.reload();
        assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR config.json")), r.toString());
        assertTrue(r.contains("OK badwords: 3 reglas"), r.toString());
    }

    @Test
    void aSwapThatThrowsIsReportedAndDoesNotCorruptState() throws Exception {
        ConfigManager cm = manager();
        cm.register(new ReloadParticipant() {
            public String name() { return "x"; }
            public Runnable prepare(Path d) { return () -> { throw new IllegalStateException("boom"); }; }
        });
        List<String> r = cm.reload();
        assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR x: el cambio fallo")), r.toString());
        assertNotNull(cm.current());
    }

    @Test
    void everyChangedRestartOnlyKeyIsReportedAndKept() throws Exception {
        ConfigManager cm = manager();
        ClansConfig c = ConfigManager.parseString(ConfigManager.GSON.toJson(cm.current()));
        c.timezone = "Europe/Madrid";
        c.db.host = "1.2.3.4";
        c.redis.port = 1234;
        c.db.pool.maxLifetimeSeconds = 600; // db.pool is live: must NOT be reported
        c.economy.currency = "x:y";
        c.courier.enabled = true; // live since C9
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        List<String> r = cm.reload();
        for (String k : List.of("timezone", "db.host", "redis.port", "economy.currency")) {
            assertTrue(r.stream().anyMatch(l -> l.startsWith("IGNORADO " + k)), k + " in " + r);
        }
        assertEquals("America/Santiago", cm.current().timezone);
        assertEquals(600, cm.current().db.pool.maxLifetimeSeconds, "db.pool is live");
        assertEquals("1.2.3.4".equals(cm.current().db.host) ? "x" : "10.0.0.57", cm.current().db.host, "the rest of db.* keeps its boot value");
        assertFalse(r.stream().anyMatch(l -> l.startsWith("IGNORADO db.pool") || l.startsWith("IGNORADO courier")), r.toString());
        assertTrue(cm.current().courier.enabled);
    }

    @Test
    void liveKeysApplyOnReload() throws Exception {
        ConfigManager cm = manager();
        ClansConfig c = ConfigManager.parseString(ConfigManager.GSON.toJson(cm.current()));
        c.courier.perMinute = 9;
        c.nametag.enabled = false;
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        List<String> r = cm.reload();
        assertFalse(r.stream().anyMatch(l -> l.startsWith("IGNORADO")), r.toString());
        assertEquals(9, cm.current().courier.perMinute);
        assertFalse(cm.current().nametag.enabled);
    }

    @Test
    void forcedReadOnlyIsNotLostAcrossReloads() throws Exception {
        ConfigManager cm = manager();
        ClansConfig published = cm.current();
        cm.forceReadOnly();
        assertFalse(published.readOnly, "the published object is never mutated");
        assertTrue(cm.readOnly());
        cm.reload();
        assertTrue(cm.current().readOnly);
    }

    // ------------------------------------------------------------------------------------------ F2

    @Test
    void layeredJsonOverlaysDiskOnBundledAndIgnoresMeta() throws Exception {
        JsonObject base = JsonParser.parseString("{\"a\":\"1\",\"b\":\"2\",\"_version\":1}").getAsJsonObject();
        Path f = dir.resolve("x.json");
        Files.writeString(f, "{\"a\":\"DISCO\",\"_version\":0}", StandardCharsets.UTF_8);
        JsonObject m = LayeredJson.load(base, f);
        assertEquals("DISCO", m.get("a").getAsString());
        assertEquals("2", m.get("b").getAsString(), "a key only in the newer jar is added");
        assertEquals(List.of("b"), LayeredJson.missingOnDisk(base, LayeredJson.readFile(f)), "_version is not content");
        assertTrue(LayeredJson.isMeta("_styles"));
    }

    @Test
    void layeredJsonRejectsCorruptAndNonObject() {
        assertThrows(IOException.class, () -> LayeredJson.parseObject(new StringReader("{nope"), "x"));
        assertThrows(IOException.class, () -> LayeredJson.parseObject(new StringReader("[1,2]"), "x"));
    }

    // ------------------------------------------------------------------------------------------ F3

    @Test
    void periodicRearmsWithTheNewPeriodAndStops() throws Exception {
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        try {
            AtomicLong period = new AtomicLong(20);
            AtomicInteger runs = new AtomicInteger();
            CountDownLatch five = new CountDownLatch(5);
            Periodic p = new Periodic(ex, () -> { runs.incrementAndGet(); five.countDown(); }, period::get, 10, 1000).start(0);
            assertTrue(five.await(3, TimeUnit.SECONDS));
            period.set(60_000); // clamps to maxMs = 1000; the next run is re-armed with it
            assertEquals(1000, p.clamp(60_000));
            assertEquals(10, p.clamp(1));
            p.stop();
            int after = runs.get();
            Thread.sleep(150);
            assertTrue(runs.get() - after <= 1, "stop cancels the schedule");
            assertTrue(p.stopped());
        } finally {
            ex.shutdownNow();
        }
    }

    // ------------------------------------------------------------------------------------------ F4

    @Test
    void everyDefaultKeyHasASpecAndTheSpecDefaultIsValid() {
        for (String k : SettingKeys.defaults().keySet()) assertTrue(SettingSpecs.find(k).isPresent(), "no spec for " + k);
        for (SettingSpec s : SettingSpecs.all().values()) assertNull(s.check(s.def()), s.key() + " default must validate");
        ClanSettings d = ClanSettings.defaults();
        assertNull(SettingSpecs.validate("maxOfficers", "4", d));
    }

    @Test
    void settingValidationRejectsTyposRangesAndShapes() {
        ClanSettings d = ClanSettings.defaults();
        assertNotNull(SettingSpecs.validate("maxOfficerz", "4", d), "typo");
        assertNull(SettingSpecs.validate("x.mio", "1", d), "x. keys are free");
        assertNotNull(SettingSpecs.validate("maxOfficers", "abc", d), "non numeric used to become 0");
        assertTrue(SettingSpecs.validate("maxOfficers", "99", d).contains("0 y 20"), "range in the message");
        assertNotNull(SettingSpecs.validate(SettingKeys.TAX_BASE, "1,2,3", d), "csv length");
        assertNotNull(SettingSpecs.validate(SettingKeys.LEVEL_SLOTS, "10,20", d), "level count change needs the other tables");
        assertNotNull(SettingSpecs.validate("happyHourEnabled", "quiza", d));
    }

    @Test
    void specDefaultsMatchTheOldCodeLiterals() {
        Map<String, String> d = SettingSpecs.defaults();
        assertEquals("15000", d.get("missionPrize"));
        assertEquals("250000,150000,80000", d.get("rankPrizeGold"));
        assertEquals("600,400,250", d.get("xpRank"));
        assertEquals("150", d.get("happyHourPct"));
        assertEquals("21", d.get("prizeMaxAgeDays"));
        assertEquals("clans_rank_1", d.get("prizePreset.RANK_1"));
    }

    // ------------------------------------------------------------------------------------------ C3

    @Test
    void membershipRulesFollowSettingsAndDefaultsEqualTheConstants() {
        try {
            assertEquals(MembershipRules.Params.DEFAULT, MembershipRules.live());
            MembershipRules.apply(new ClanSettings(Map.of("maxOfficers", "5", "inviteTtlSeconds", "60", "disbandDelayHours", "1")));
            assertEquals(5, MembershipRules.live().maxOfficers());
            assertTrue(MembershipRules.officerSlotFree(4));
            assertEquals(60L, MembershipRules.live().inviteTtlS());
            assertTrue(MembershipRules.disbandDue(1_000L, 1_000L + 3_600L));
            assertEquals(MembershipRules.LEAVE_COOLDOWN_S, MembershipRules.live().leaveCooldownS(), "untouched keys keep defaults");
            MembershipRules.apply(new ClanSettings(Map.of("maxOfficers", "basura")));
            assertEquals(3, MembershipRules.live().maxOfficers(), "a bad row keeps the default");
        } finally {
            MembershipRules.apply(ClanSettings.defaults());
        }
    }

    // ------------------------------------------------------------------------------------------ C1

    @Test
    void messagesDiskOverlayWinsMissingKeysFallBackAndBadFileKeepsOldMap() throws Exception {
        MembershipMessages.reload();
        String original = MembershipMessages.plain("ok.left", "tiempo", "3 dias");
        Path f = dir.resolve("messages_es.json");
        // first prepare writes the default file with every bundled key
        MembershipMessages.prepare(dir).run();
        assertTrue(Files.exists(f));
        JsonObject written = LayeredJson.readFile(f);
        assertEquals(3, written.size(), "overlay only: _version + _help + _styles (no frozen copy of the jar texts)");
        assertEquals(MembershipMessages.bundled().size() + 1, LayeredJson.readFile(dir.resolve(MembershipMessages.DEFAULTS_FILE)).size(), "reference file = every bundled key + _help");
        assertTrue(MembershipMessages.plain("ok.invite_sent", "jugador", "X").contains("5 minutos"), "live rule placeholder at the default");
        assertEquals(original, MembershipMessages.plain("ok.left", "tiempo", "3 dias"), "defaults render identically");

        // edit: disk wins, a deleted key falls back to the jar
        written.addProperty("ok.left", "+Saliste. Vuelves en {tiempo}!");
        written.remove("error.internal");
        Files.writeString(f, ConfigManager.GSON.toJson(written), StandardCharsets.UTF_8);
        MembershipMessages.prepare(dir).run();
        assertEquals("Saliste. Vuelves en 3 dias!", MembershipMessages.plain("ok.left", "tiempo", "3 dias"));
        assertTrue(MembershipMessages.has("error.internal"));

        // broken file: prepare throws, the live map is untouched
        written.addProperty("ok.left", "+llave {sin cerrar");
        Files.writeString(f, ConfigManager.GSON.toJson(written), StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> MembershipMessages.prepare(dir));
        assertEquals("Saliste. Vuelves en 3 dias!", MembershipMessages.plain("ok.left", "tiempo", "3 dias"));

        // invalid style colour and section sign are rejected too
        written.addProperty("ok.left", "+ok");
        JsonObject st = new JsonObject();
        st.addProperty("!", "rojo");
        written.add("_styles", st);
        Files.writeString(f, ConfigManager.GSON.toJson(written), StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> MembershipMessages.prepare(dir));
        written.remove("_styles");
        written.addProperty("ok.left", "§cmalo");
        Files.writeString(f, ConfigManager.GSON.toJson(written), StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> MembershipMessages.prepare(dir));

        // not valid JSON at all
        Files.writeString(f, "{ roto", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> MembershipMessages.prepare(dir));
        MembershipMessages.reload();
    }

    @Test
    void deepMergeKeepsSiblingsAndNullBlocksAreRejected() throws Exception {
        JsonObject base = com.google.gson.JsonParser.parseString("{\"menus\":{\"a\":\"1\",\"b\":\"2\"},\"rules\":[1,2]}").getAsJsonObject();
        JsonObject over = com.google.gson.JsonParser.parseString("{\"menus\":{\"a\":\"9\"},\"rules\":[3]}").getAsJsonObject();
        JsonObject m = LayeredJson.merge(base, over);
        assertEquals("9", m.getAsJsonObject("menus").get("a").getAsString());
        assertEquals("2", m.getAsJsonObject("menus").get("b").getAsString(), "partial nested object keeps the other defaults");
        assertEquals(1, m.getAsJsonArray("rules").size(), "arrays are replaced whole");
        assertEquals(java.util.List.of("menus.b"), LayeredJson.missingOnDisk(base, over));
        ClansConfig c = new ClansConfig();
        c.nodeId = "survival";
        c.economy = null;
        assertTrue(c.validate().stream().anyMatch(x -> x.startsWith("economy")));
        c.economy = new ClansConfig.Economy();
        c.nametag = null;
        assertTrue(c.validate().stream().anyMatch(x -> x.startsWith("nametag")));
        assertEquals(java.util.List.of("nameTag"), LayeredJson.unknownKeys(ConfigManager.GSON.toJsonTree(new ClansConfig()).getAsJsonObject(),
                com.google.gson.JsonParser.parseString("{\"nameTag\":{\"enabled\":false},\"nametag\":{}}").getAsJsonObject()));
    }

    @Test
    void messagesNoticeMaxIsConfigurableAndCapped() throws Exception {
        MembershipMessages.reload();
        MembershipMessages.prepare(dir).run();
        JsonObject o = LayeredJson.readFile(dir.resolve("messages_es.json"));
        o.addProperty("notice.max", "40");
        o.addProperty("x.largo", "a".repeat(100));
        Files.writeString(dir.resolve("messages_es.json"), ConfigManager.GSON.toJson(o), StandardCharsets.UTF_8);
        MembershipMessages.prepare(dir).run();
        assertEquals(40, MembershipMessages.plain("x.largo").length());
        o.addProperty("notice.max", "9999");
        Files.writeString(dir.resolve("messages_es.json"), ConfigManager.GSON.toJson(o), StandardCharsets.UTF_8);
        MembershipMessages.prepare(dir).run();
        assertEquals(100, MembershipMessages.plain("x.largo").length(), "capped by the 256-char column, not by the 100 of this text");
        MembershipMessages.reload();
    }

    // ------------------------------------------------------------------------------------------ C8

    @Test
    void menusDefaultsChooseLikeTheOldCode() {
        MenusConfig c = MenusConfig.defaults();
        assertEquals("clan_sin_clan", c.choose(new MenusConfig.Ctx(false, true, "", "", 0, "")));
        assertEquals("clan_menu_display", c.choose(new MenusConfig.Ctx(true, false, "ACTIVE", "LEADER", 3, "GOLD")));
        assertEquals("clan_menu_congelado", c.choose(new MenusConfig.Ctx(true, true, "FROZEN", "LEADER", 3, "GOLD")));
        assertEquals("clan_menu_lider", c.choose(new MenusConfig.Ctx(true, true, "GRACE", "LEADER", 3, "GOLD")));
        assertEquals("clan_menu_miembro", c.choose(new MenusConfig.Ctx(true, true, "ACTIVE", "OFFICER", 3, "GOLD")));
        assertEquals("execute as Steve run ceremony js clan_open_clan_menu_lider", c.command("Steve", "clan_menu_lider"));
    }

    @Test
    void menusFileRoundTripsAndNewRulesWork() {
        MenusConfig d = MenusConfig.defaults();
        MenusConfig again = MenusConfig.parse(d.toJson());
        assertEquals(d.rules().size(), again.rules().size());
        JsonObject o = d.toJson();
        o.add("rules", JsonParser.parseString("[{\"if\":{\"role\":\"OFFICER\",\"minLevel\":3},\"menu\":\"clan_menu_oficial\"},{\"menu\":\"clan_menu_miembro\"}]"));
        o.add("extra", JsonParser.parseString("{\"ranking\":\"clan_ranking\"}"));
        MenusConfig c = MenusConfig.parse(o);
        assertEquals("clan_menu_oficial", c.choose(new MenusConfig.Ctx(true, true, "ACTIVE", "OFFICER", 3, "GOLD")));
        assertEquals("clan_menu_miembro", c.choose(new MenusConfig.Ctx(true, true, "ACTIVE", "OFFICER", 2, "GOLD")));
        assertEquals("clan_ranking", c.resolveKey("ranking"));
        assertNull(c.resolveKey("nada"));
    }

    @Test
    void menusRejectsBadTemplatesIdsAndPredicates() {
        for (String tpl : List.of("run ceremony js {script}", "execute as {player} run ceremony js", "execute as {player} run ceremony js {script}; op {player}",
                "execute as {player} run ceremony js {script}\nstop", "execute as {player} run {otro} {script}")) {
            JsonObject o = MenusConfig.defaults().toJson();
            o.addProperty("openCommand", tpl);
            assertThrows(IllegalArgumentException.class, () -> MenusConfig.parse(o), tpl);
        }
        JsonObject o = MenusConfig.defaults().toJson();
        o.add("menus", JsonParser.parseString("{\"leader\":\"Clan Lider;stop\"}"));
        assertThrows(IllegalArgumentException.class, () -> MenusConfig.parse(o));
        JsonObject p = MenusConfig.defaults().toJson();
        p.add("rules", JsonParser.parseString("[{\"if\":{\"magia\":true},\"menu\":\"a\"}]"));
        assertThrows(IllegalArgumentException.class, () -> MenusConfig.parse(p));
    }

    @Test
    void menusCommandRefusesUnsafePlayerNames() {
        MenusConfig c = MenusConfig.defaults();
        assertNull(c.command("a b", "clan_menu_lider"));
        assertNull(c.command("x;op x", "clan_menu_lider"));
        assertNull(c.command("Steve", "../x"));
    }

    @Test
    void menusParticipantWritesDefaultReloadsAndKeepsOldOnBadFile() throws Exception {
        List<MenusConfig> sink = new ArrayList<>();
        MenusConfig.File part = new MenusConfig.File(sink::add);
        part.prepare(dir).run();
        assertEquals(1, sink.size());
        assertTrue(Files.exists(dir.resolve("menus.json")));
        JsonObject o = LayeredJson.readFile(dir.resolve("menus.json"));
        o.addProperty("scriptPrefix", "otro_");
        Files.writeString(dir.resolve("menus.json"), ConfigManager.GSON.toJson(o), StandardCharsets.UTF_8);
        part.prepare(dir).run();
        assertEquals("otro_", sink.get(1).scriptPrefix());
        Files.writeString(dir.resolve("menus.json"), "{\"openCommand\":\"say hola\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> part.prepare(dir));
        assertEquals(2, sink.size(), "nothing swapped");
    }
}
