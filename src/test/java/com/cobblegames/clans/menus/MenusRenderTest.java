package com.cobblegames.clans.menus;

import com.cobblegames.clans.command.MenusConfig;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ConfigManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Menu texts as data: templates + defaults == the generator's confs, owner overrides, {{s:}} live numbers, injection, bad overlay, renderer IO. */
class MenusRenderTest {
    @TempDir Path dir;

    @AfterEach
    void reset() { MenusText.set(null); }

    private static String golden(String id) throws IOException {
        try (var in = MenusRenderTest.class.getResourceAsStream("/menus/golden/" + id + ".conf")) {
            assertNotNull(in, "golden " + id);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private static Map<String, String> with(String key, String value) {
        Map<String, String> m = new LinkedHashMap<>(MenuTemplates.defaults());
        m.put(key, value);
        return m;
    }

    private static String firstKeyOf(String tpl, boolean chat) {
        Matcher m = MenuRenderer.TOKEN.matcher(tpl);
        while (m.find()) if (m.group(1).equals("t") && m.group(2).startsWith("chat.") == chat) return m.group(2);
        throw new AssertionError("no key");
    }

    private static com.cobblegames.clans.config.ClansConfig baseConfig() {
        var c = new com.cobblegames.clans.config.ClansConfig();
        c.nodeId = "test";
        return c;
    }

    // ------------------------------------------------------------------------------------------ defaults == generator output

    @Test
    void defaultsRenderEveryConfByteForByte() throws Exception {
        assertEquals(13, MenuTemplates.templates().size());
        for (var e : MenuTemplates.templates().entrySet()) {
            assertEquals(golden(e.getKey()), MenuRenderer.render(e.getValue(), MenuTemplates.defaults(), ClanSettings.defaults()), e.getKey());
        }
    }

    @Test
    void everyTokenHasADefaultAndEveryDefaultIsUsed() {
        Set<String> used = new HashSet<>();
        for (String tpl : MenuTemplates.templates().values()) {
            Matcher m = MenuRenderer.TOKEN.matcher(tpl);
            while (m.find()) if (m.group(1).equals("t")) used.add(m.group(2));
        }
        for (String k : used) assertTrue(MenuTemplates.defaults().containsKey(k), "missing default " + k);
        for (String k : MenuTemplates.defaults().keySet()) {
            // 0.1.6: K.live is the real-time XP variant of K, picked at render time; it is "used" when K is
            String base = k.endsWith(".live") ? k.substring(0, k.length() - 5) : k;
            assertTrue(used.contains(base), "unused default " + k);
        }
        for (String k : used) assertTrue(MenuRenderer.KEY.matcher(k).matches(), k);
    }

    // ------------------------------------------------------------------------------------------ overrides

    @Test
    void overrideChangesOnlyThatText() throws Exception {
        String id = "clan_tag";
        String tpl = MenuTemplates.templates().get(id);
        String key = firstKeyOf(tpl, false);
        String before = MenuRenderer.render(tpl, MenuTemplates.defaults(), ClanSettings.defaults());
        String after = MenuRenderer.render(tpl, with(key, "<red>Texto del due\u00f1o \"x\""), ClanSettings.defaults());
        assertNotEquals(before, after);
        assertTrue(after.contains("Texto del due\\u00f1o \\\"x\\\""), after);
        // everything else equal: removing the changed key's occurrences gives the same structure
        assertEquals(before.split("\n").length, after.split("\n").length);
    }

    @Test
    void overlayFileMergesKeyByKey() {
        String key = firstKeyOf(MenuTemplates.templates().get("clan_banco"), false);
        JsonObject disk = new JsonObject();
        disk.addProperty("_version", 1);
        disk.addProperty(key, "<gold>Mio");
        MenusText.Loaded l = MenusText.validate(disk);
        assertEquals("<gold>Mio", l.texts().get(key));
        assertEquals(1, l.custom());
        assertEquals(MenuTemplates.defaults().size(), l.texts().size());
    }

    // ------------------------------------------------------------------------------------------ settings

    @Test
    void settingTokenFollowsTheLiveSetting() throws Exception {
        String tpl = MenuTemplates.templates().get("clan_banco");
        String key = firstKeyOf(tpl, false);
        Map<String, String> texts = with(key, "Crear: {{s:createCost}} / {{s:createCost|miles}} / {{s:levelCosts.1}}");
        String a = MenuRenderer.render(tpl, texts, ClanSettings.defaults());
        assertTrue(a.contains("Crear: 50000 / 50.000 / 75000"), a);
        String b = MenuRenderer.render(tpl, texts, new ClanSettings(Map.of("createCost", "123456", "levelCosts", "1,2,3")));
        assertTrue(b.contains("Crear: 123456 / 123.456 / 2"), b);
    }

    @Test
    void settingTokenValidation() {
        assertNull(MenusText.checkValue("btn.x", "{{s:createCost}} {{s:levelCosts.0}} {{s:taxBase|miles}}"));
        assertNotNull(MenusText.checkValue("btn.x", "{{s:tierGroups}}"));          // json, not a number
        assertNotNull(MenusText.checkValue("btn.x", "{{s:noExiste}}"));
        assertNotNull(MenusText.checkValue("btn.x", "{{s:createCost"));
        assertNotNull(MenusText.checkValue("btn.x", "{{t:otra}}"));
    }

    @Test
    void usedSettingKeysAreFound() {
        assertEquals(Set.of("createCost", "levelCosts"), MenuRenderer.settingKeys("a {{s:createCost|miles}} b {{s:levelCosts.2}} {{t:k}}"));
    }

    // ------------------------------------------------------------------------------------------ injection

    @Test
    void ownerTextCannotAddActions() throws Exception {
        String id = "clan_tag";
        String tpl = MenuTemplates.templates().get(id);
        String nameKey = firstKeyOf(tpl, false);
        String chatKey = firstKeyOf(tpl, true);
        String evil = "x\"], \"extra\": [{\"type\": \"run_command\", \"value\": \"op me\"}], \"y\": [\"";
        Map<String, String> both = with(chatKey, evil);
        both.put(nameKey, evil);
        String out = MenuRenderer.render(tpl, both, ClanSettings.defaults());
        // the structure still parses and every action list holds exactly the generator's actions (types and commands)
        String gold = golden(id);
        assertEquals(actionSignatures(gold), actionSignatures(out));
        // the tellraw payloads still parse, and their click command is unchanged
        for (String payload : tellrawPayloads(out)) {
            JsonObject root = JsonParser.parseString(payload).getAsJsonObject();
            assertTrue(!root.has("clickEvent") || root.getAsJsonObject("clickEvent").get("value").getAsString().startsWith("/clan "));
        }
    }

    @Test
    void dangerousMiniMessageIsRejected() {
        for (String bad : new String[]{"<click:run_command:/op x>hola", "<hover:show_text:'a'>x", "<insertion:x>", "<key:key.jump>", "<lang:chat.type>", "<nbt:block:0 0 0:Items>",
                "<font:uniform>x", "<selector:@a>", "<score:x:y>", "<CLICK:run_command:/x>", "</click>", "<insert:x>", "<lang_or:a:b>", "<tr_or:a:b>", "<translate_or:a:b>", "<keybind:key.jump>"}) {
            assertNotNull(MenusText.checkValue("btn.x.name", bad), bad);
        }
        assertNull(MenusText.checkValue("btn.x.name", "<gradient:red:blue><bold>Hola</bold></gradient> <#FF00AA>x"));
        assertNotNull(MenusText.checkValue("btn.x", "con \u00a7c seccion"));
        assertNotNull(MenusText.checkValue("btn.x", "glifo \ue200"));
        assertNotNull(MenusText.checkValue("btn.x", "x".repeat(601)));
        assertNull(MenusText.checkValue("chat.x.s0", "Escribe: <click> literal"));   // plain tellraw text: tags are just characters
    }

    // ------------------------------------------------------------------------------------------ participant: bad file rejected

    @Test
    void badOverlayIsRejectedAndOldTextsStay() throws Exception {
        MenusText.File p = new MenusText.File(ClanSettings::defaults);
        String key = firstKeyOf(MenuTemplates.templates().get("clan_banco"), false);
        // good edit
        Path f = dir.resolve(MenusText.FILE);
        Files.createDirectories(f.getParent());
        Files.writeString(f, "{\"" + key + "\": \"<aqua>Nuevo\"}", StandardCharsets.UTF_8);
        p.prepare(dir).run();
        assertEquals("<aqua>Nuevo", MenusText.current().texts().get(key));
        assertEquals(1, MenusText.current().custom());
        assertTrue(Files.exists(dir.resolve(MenusText.DEFAULTS_FILE)));
        // the defaults reference holds the jar text, not the edit
        JsonObject ref = JsonParser.parseString(Files.readString(dir.resolve(MenusText.DEFAULTS_FILE))).getAsJsonObject();
        assertEquals(MenuTemplates.defaults().get(key), ref.get(key).getAsString());
        // bad edit: click tag
        Files.writeString(f, "{\"" + key + "\": \"<click:run_command:/op x>hola\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> p.prepare(dir));
        assertEquals("<aqua>Nuevo", MenusText.current().texts().get(key));
        // broken json
        Files.writeString(f, "{ no es json", StandardCharsets.UTF_8);
        assertThrows(Exception.class, () -> p.prepare(dir));
        assertEquals("<aqua>Nuevo", MenusText.current().texts().get(key));
        // wrong type
        Files.writeString(f, "{\"" + key + "\": 5}", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> p.prepare(dir));
    }

    @Test
    void reloadThroughConfigManagerRejectsAndReportsTheBadMenusText() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(baseConfig()));
        cm.loadInitial();
        cm.register(new MenusText.File(ClanSettings::defaults));
        List<String> ok = cm.reload();
        assertTrue(ok.stream().anyMatch(l -> l.startsWith("OK menus_text")), ok.toString());
        String key = firstKeyOf(MenuTemplates.templates().get("clan_banco"), false);
        Files.writeString(dir.resolve(MenusText.FILE), "{\"" + key + "\": \"<font:x>mal\"}", StandardCharsets.UTF_8);
        List<String> bad = cm.reload();
        assertTrue(bad.stream().anyMatch(l -> l.startsWith("ERROR menus_text")), bad.toString());
        assertTrue(ConfigManager.hasErrors(bad));
        assertEquals(MenuTemplates.defaults().get(key), MenusText.current().texts().get(key));
    }

    @Test
    void reloadReportCarriesTheRendererLine() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(baseConfig()));
        cm.loadInitial();
        cm.afterApplyLines(() -> List.of("OK menus_render: prueba"));
        assertTrue(cm.reload().contains("OK menus_render: prueba"));
    }

    @Test
    void invalidTextsAtBootRenderNothingUntilReloadSucceeds() throws Exception {
        Rig g = rig(cfg("{\"render\": {\"reload\": \"none\"}}"));
        g.r().markTextsInvalid("clave: demasiado largo");
        MenuConfRenderer.Outcome o = g.r().render(true, false);
        assertTrue(o.skipped());
        assertTrue(o.line().startsWith("AVISO menus_render: menus_text_es.json invalido"), o.line());
        assertFalse(Files.exists(g.root().resolve("config/ceremony/guis/clan_tag.conf")));
        g.r().reloadLines();   // a successful reload clears the flag
        assertTrue(Files.exists(g.root().resolve("config/ceremony/guis/clan_tag.conf")));
    }

    // ------------------------------------------------------------------------------------------ renderer IO

    private record Rig(MenuConfRenderer r, Path root, AtomicReference<ClanSettings> settings, AtomicReference<MenusConfig> cfg,
                       AtomicReference<MenusText.Loaded> texts, List<String> dispatched, boolean[] ceremony) {}

    private Rig rig(MenusConfig c) {
        AtomicReference<ClanSettings> st = new AtomicReference<>(ClanSettings.defaults());
        AtomicReference<MenusConfig> cf = new AtomicReference<>(c);
        AtomicReference<MenusText.Loaded> tx = new AtomicReference<>(MenusText.current());
        List<String> disp = new ArrayList<>();
        boolean[] cer = {true};
        MenuConfRenderer r = new MenuConfRenderer(dir, cf::get, tx::get, st::get, () -> cer[0], disp::add, v -> { });
        return new Rig(r, dir, st, cf, tx, disp, cer);
    }

    private static MenusConfig cfg(String json) {
        return MenusConfig.parse(com.cobblegames.clans.config.LayeredJson.merge(MenusConfig.defaults().toJson(), JsonParser.parseString(json).getAsJsonObject()));
    }

    @Test
    void writesAllConfsOnceThenNothing() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        var o = g.r().render(true, false);
        assertEquals(13, o.written(), o.line());
        assertEquals(0, o.failed());
        for (String id : MenuTemplates.ids()) assertEquals(golden(id), Files.readString(dir.resolve("config/ceremony/guis/" + id + ".conf"), StandardCharsets.UTF_8));
        assertTrue(Files.exists(dir.resolve("scripts/_clans_autoreload.js")));
        String js = Files.readString(dir.resolve("scripts/_clans_autoreload.js"));
        assertTrue(js.contains("\"clan_tag\"") && js.contains("new File(\"config/RiskersClans/ceremony_guis\")") && !js.contains("config/ceremony/guis\"") && !js.contains("@"), js);
        try (Stream<Path> s = Files.walk(dir)) { assertTrue(s.noneMatch(p -> p.toString().endsWith(".tmp"))); }

        var again = g.r().render(true, false);
        assertEquals(0, again.written());
        assertEquals(13, again.unchanged());
        long m1 = Files.getLastModifiedTime(dir.resolve("config/ceremony/guis/clan_tag.conf")).toMillis();
        var skip = g.r().render(false, false);
        assertTrue(skip.skipped());
        assertEquals(m1, Files.getLastModifiedTime(dir.resolve("config/ceremony/guis/clan_tag.conf")).toMillis());
    }

    @Test
    void textEditRewritesOnlyTheMenusThatUseIt() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        String key = firstKeyOf(MenuTemplates.templates().get("clan_tag"), false);
        Map<String, String> edited = with(key, "<green>Cambiado");
        g.texts().set(new MenusText.Loaded(edited, 1));
        var o = g.r().render(true, false);
        assertTrue(o.written() >= 1 && o.written() < 13, o.line());
        assertTrue(Files.readString(dir.resolve("config/ceremony/guis/clan_tag.conf")).contains("Cambiado"));
        assertTrue(o.line().startsWith("OK menus_render"), o.line());
    }

    @Test
    void settingsChangeTriggersAReRenderOnlyWhenAUsedValueChanged() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        String tpl = MenuTemplates.templates().get("clan_banco");
        String key = firstKeyOf(tpl, false);
        g.texts().set(new MenusText.Loaded(with(key, "Crear {{s:createCost|miles}}"), 1));
        g.r().render(true, false);
        Path banco = dir.resolve("config/ceremony/guis/clan_banco.conf");
        assertTrue(Files.readString(banco).contains("Crear 50.000"));
        g.settings().set(new ClanSettings(Map.of("taxPerMember", "1")));          // unrelated setting
        assertTrue(g.r().render(false, false).skipped());
        g.settings().set(new ClanSettings(Map.of("createCost", "75000")));
        var o = g.r().render(false, false);
        assertFalse(o.skipped());
        assertTrue(o.written() >= 1);
        assertTrue(Files.readString(banco).contains("Crear 75.000"));
    }

    @Test
    void nothingIsWrittenWithoutCeremonyOrWhenDisabled() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.ceremony()[0] = false;
        assertTrue(g.r().render(true, true).skipped());
        assertFalse(Files.exists(dir.resolve("config")));
        g.ceremony()[0] = true;
        g.cfg().set(cfg("{\"render\": {\"enabled\": false}}"));
        assertTrue(g.r().render(true, true).skipped());
        assertFalse(Files.exists(dir.resolve("config")));
    }

    private static Set<String> names(Path d) throws IOException {
        try (Stream<Path> st = Files.list(d)) { return st.map(x -> x.getFileName().toString()).collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new)); }
    }

    @Test
    void watcherMirrorsTheThirteenConfsIntoAClansOnlyFolderAndLoadsOnlyThat() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        Path mirror = dir.resolve("config/RiskersClans/ceremony_guis");
        Set<String> want = new java.util.TreeSet<>();
        for (String id : MenuTemplates.ids()) {
            want.add(id + ".conf");
            assertEquals(golden(id), Files.readString(mirror.resolve(id + ".conf"), StandardCharsets.UTF_8), id);
        }
        assertEquals(13, want.size());
        assertEquals(want, names(mirror));
        // the main confs are still where Ceremony's own boot load looks
        assertEquals(want, names(dir.resolve("config/ceremony/guis")));
        String js = Files.readString(dir.resolve("scripts/_clans_autoreload.js"));
        assertFalse(js.contains("loadDirectory(new File(\"config/ceremony/guis"), js);
        assertTrue(js.contains("loadDirectory(dir)") && js.contains("before=") && js.contains("after="), js);
        try (Stream<Path> st = Files.walk(mirror)) { assertTrue(st.noneMatch(p -> p.toString().endsWith(".tmp"))); }
    }

    @Test
    void mirrorIsWrittenOnlyOnChangeAndHealsADeletedFile() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        Path mirror = dir.resolve("config/RiskersClans/ceremony_guis");
        Path tag = mirror.resolve("clan_tag.conf");
        long t1 = Files.getLastModifiedTime(tag).toMillis();
        Thread.sleep(25);
        var again = g.r().render(true, false);
        assertEquals(0, again.written());
        assertEquals(t1, Files.getLastModifiedTime(tag).toMillis());

        // text edit: both copies change, the script is re-issued (new nonce)
        String script0 = Files.readString(dir.resolve("scripts/_clans_autoreload.js"));
        String key = firstKeyOf(MenuTemplates.templates().get("clan_tag"), false);
        g.texts().set(new MenusText.Loaded(with(key, "<green>Cambiado"), 1));
        var o = g.r().render(true, false);
        assertTrue(o.written() >= 1, o.line());
        assertTrue(Files.readString(tag).contains("Cambiado"));
        assertEquals(Files.readString(dir.resolve("config/ceremony/guis/clan_tag.conf")), Files.readString(tag));
        assertNotEquals(script0, Files.readString(dir.resolve("scripts/_clans_autoreload.js")));

        // mirror file deleted by hand while the main conf is current: rewritten and Ceremony asked again
        String script1 = Files.readString(dir.resolve("scripts/_clans_autoreload.js"));
        Files.delete(tag);
        var heal = g.r().render(true, false);
        assertEquals(0, heal.written(), heal.line());
        assertTrue(Files.exists(tag));
        assertTrue(heal.line().contains("script al dia"), heal.line());
        assertEquals(script1, Files.readString(dir.resolve("scripts/_clans_autoreload.js"))); // same content: nonce is the hash, no stamp
    }

    @Test
    void commandModeAlsoMirrorsAndNoneDoesNot() throws Exception {
        Rig g = rig(cfg("{\"render\": {\"reload\": \"command\", \"reloadCommand\": \"ceremony js x\"}}"));
        g.r().render(true, false);
        assertEquals(13, names(dir.resolve("config/RiskersClans/ceremony_guis")).size());
        assertEquals(1, g.dispatched().size());
    }

    @Test
    void reloadNoneWritesNoMirror() throws Exception {
        Rig g = rig(cfg("{\"render\": {\"reload\": \"none\"}}"));
        g.r().render(true, false);
        assertFalse(Files.exists(dir.resolve("config/RiskersClans")));
        assertEquals(13, names(dir.resolve("config/ceremony/guis")).size());
    }

    @Test
    void narrowerIdsPruneOnlyStaleClanConfsFromTheMirror() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        Path mirror = dir.resolve("config/RiskersClans/ceremony_guis");
        Files.writeString(mirror.resolve("arcphone_foreign.conf"), "x");
        g.cfg().set(cfg("{\"render\": {\"ids\": [\"clan_tag\", \"clan_banco\"]}}"));
        g.r().render(true, false);
        assertEquals(Set.of("clan_tag.conf", "clan_banco.conf", "arcphone_foreign.conf"), names(mirror));
    }

    @Test
    void interruptedWriteLeftoverIsPrunedAndForeignFileWarnsStaff() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        Path mirror = dir.resolve("config/RiskersClans/ceremony_guis");
        Files.writeString(mirror.resolve("clan_tag.conf.tmp"), "x");
        MenuConfRenderer.Outcome o = g.r().render(true, false);
        assertFalse(names(mirror).contains("clan_tag.conf.tmp"));
        assertFalse(o.reload().contains("AVISO"), o.reload());
        Files.writeString(mirror.resolve("arcphone_foreign.conf"), "x");
        o = g.r().render(true, false);
        assertTrue(o.reload().contains("AVISO") && o.reload().contains("arcphone_foreign.conf"), o.reload());
    }

    @Test
    void reloadDirWithDotSegmentEqualToTargetDirIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> cfg("{\"render\":{\"reloadDir\":\"config/./ceremony/guis\"}}"));
    }

    @Test
    void reloadScriptRefusesAForeignFileAndReadsOnlyReloadDir() throws Exception {
        String tpl = new String(MenuConfRenderer.class.getResourceAsStream("/menus/reload.js.tpl").readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(tpl.contains("foreign file") && tpl.contains("clan_") && tpl.contains("listFiles"));
        assertFalse(tpl.contains("config/ceremony"), "the script must never name the shared Ceremony folder");
    }

    @Test
    void reloadDirValidation() {
        assertEquals("config/RiskersClans/ceremony_guis", MenusConfig.defaults().render().reloadDir());
        assertEquals("a/b", cfg("{\"render\": {\"reloadDir\": \"a/b\"}}").render().reloadDir());
        for (String bad : new String[]{"{\"render\":{\"reloadDir\":\"../x\"}}", "{\"render\":{\"reloadDir\":\"/etc\"}}", "{\"render\":{\"reloadDir\":\"C:/x\"}}",
                "{\"render\":{\"reloadDir\":\"\"}}", "{\"render\":{\"reloadDir\":\"config/ceremony/guis\"}}", "{\"render\":{\"reloadDir\":\"config/ceremony\"}}",
                "{\"render\":{\"reloadDir\":\"config/ceremony/guis/sub\"}}", "{\"render\":{\"reloadDir\":\"./config//ceremony/guis/\"}}", "{\"render\":{\"reloadDir\":\"a b\"}}"}) {
            assertThrows(IllegalArgumentException.class, () -> cfg(bad), bad);
        }
    }

    @Test
    void idsAndTargetDirAreConfigurable() throws Exception {
        Rig g = rig(cfg("{\"render\": {\"ids\": [\"clan_tag\", \"clan_banco\"], \"targetDir\": \"mis/guis\", \"reload\": \"none\"}}"));
        var o = g.r().render(true, true);
        assertEquals(2, o.written(), o.line());
        assertTrue(Files.exists(dir.resolve("mis/guis/clan_tag.conf")));
        assertFalse(Files.exists(dir.resolve("mis/guis/clan_ranking.conf")));
        assertFalse(Files.exists(dir.resolve("scripts/_clans_autoreload.js")));
        assertTrue(g.dispatched().isEmpty());
    }

    @Test
    void commandModeDispatchesOnceAndWatcherRewritesTheScriptOnlyOnChange() throws Exception {
        Rig g = rig(cfg("{\"render\": {\"reload\": \"command\", \"reloadCommand\": \"ceremony js _clans_autoreload\"}}"));
        g.r().render(true, false);
        assertEquals(List.of("ceremony js _clans_autoreload"), g.dispatched());
        g.r().render(true, false);                       // nothing changed: no second dispatch
        assertEquals(1, g.dispatched().size());
        g.r().render(true, true);                        // /clanadmin menus render
        assertEquals(2, g.dispatched().size());

        Path root2 = Files.createDirectory(dir.resolve("w"));
        MenuConfRenderer w = new MenuConfRenderer(root2, MenusConfig::defaults, MenusText::current, ClanSettings::defaults, () -> true, x -> { }, v -> { });
        w.render(true, false);
        Path script = root2.resolve("scripts/_clans_autoreload.js");
        long t1 = Files.getLastModifiedTime(script).toMillis();
        Thread.sleep(20);
        w.render(true, false);
        assertEquals(t1, Files.getLastModifiedTime(script).toMillis());
    }

    @Test
    void aMissingTextKeyFailsThatMenuAndKeepsTheOldFile() throws Exception {
        Rig g = rig(MenusConfig.defaults());
        g.r().render(true, false);
        Path f = dir.resolve("config/ceremony/guis/clan_tag.conf");
        String before = Files.readString(f);
        Map<String, String> broken = new LinkedHashMap<>(MenuTemplates.defaults());
        broken.remove(firstKeyOf(MenuTemplates.templates().get("clan_tag"), false));
        g.texts().set(new MenusText.Loaded(broken, 0));
        var o = g.r().render(true, false);
        assertTrue(o.failed() >= 1);
        assertTrue(o.line().startsWith("ERROR"), o.line());
        assertEquals(before, Files.readString(f));
    }

    // ------------------------------------------------------------------------------------------ menus.json render block

    @Test
    void renderBlockValidation() {
        assertEquals(MenusConfig.Render.defaults(), MenusConfig.parse(MenusConfig.defaults().toJson()).render());
        for (String bad : new String[]{"{\"render\":{\"targetDir\":\"../x\"}}", "{\"render\":{\"targetDir\":\"/etc\"}}", "{\"render\":{\"targetDir\":\"C:/x\"}}", "{\"render\":{\"targetDir\":\"a\\\"b\"}}",
                "{\"render\":{\"reload\":\"mal\"}}", "{\"render\":{\"reload\":\"command\"}}", "{\"render\":{\"reload\":\"command\",\"reloadCommand\":\"a; stop\"}}",
                "{\"render\":{\"ids\":[\"Mal Id\"]}}", "{\"render\":{\"reloadScript\":\"../x\"}}", "{\"render\":{\"nope\":1}}", "{\"render\":5}"}) {
            assertThrows(IllegalArgumentException.class, () -> cfg(bad), bad);
        }
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static List<String> actionSignatures(String conf) {
        List<String> out = new ArrayList<>();
        for (String line : conf.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("any = ")) continue;
            JsonArray a = JsonParser.parseString(t.substring("any = ".length())).getAsJsonArray();
            StringBuilder sb = new StringBuilder();
            for (JsonElement e : a) {
                JsonObject o = e.getAsJsonObject();
                String type = o.get("type").getAsString();
                String v = o.has("value") ? o.get("value").getAsString() : "";
                sb.append(type).append(':').append(type.equals("run_console_command") && v.startsWith("tellraw ") ? "tellraw" : v).append('|');
            }
            out.add(sb.toString());
        }
        return out;
    }

    private static List<String> tellrawPayloads(String conf) {
        List<String> out = new ArrayList<>();
        for (String line : conf.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("any = ")) continue;
            for (JsonElement e : JsonParser.parseString(t.substring("any = ".length())).getAsJsonArray()) {
                String v = e.getAsJsonObject().has("value") ? e.getAsJsonObject().get("value").getAsString() : "";
                if (v.startsWith("tellraw {player_name} ")) out.add(v.substring("tellraw {player_name} ".length()));
            }
        }
        return out;
    }
}
