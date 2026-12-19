package com.cobblegames.clans.config;

import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.membership.MembershipRules;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.tag.ContrastCheck;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.week.AnnounceText;
import com.cobblegames.clans.week.WeekCalendar;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** C1 (numeric placeholders, /clanadmin mensajes) and C2 (Spanish moved out of Java): defaults equal the old text, a reload changes it, bad values are rejected. */
class ConfigurableTextTest {
    @TempDir Path dir;

    @BeforeEach @AfterEach
    void reset() {
        MembershipMessages.reload();
        MembershipRules.apply(ClanSettings.defaults());
    }

    /** Writes the given overlay keys to messages_es.json and swaps them in, exactly like /clanadmin recargar. */
    private void overlay(Map<String, String> keys) throws Exception {
        MembershipMessages.prepare(dir).run();
        Path f = dir.resolve("messages_es.json");
        JsonObject o = LayeredJson.readFile(f);
        keys.forEach(o::addProperty);
        Files.writeString(f, ConfigManager.GSON.toJson(o), StandardCharsets.UTF_8);
        MembershipMessages.prepare(dir).run();
    }

    private static String str(net.minecraft.text.Text t) { return t.getString(); }

    // ------------------------------------------------------------------------------------------ C1 numeric placeholders

    @Test
    void numericPlaceholdersRenderTheOldTextAtDefaults() {
        assertEquals("Clan X creado. Eres su líder. Disfruta 2 semanas sin impuesto.", str(MembershipMessages.text("ok.created", "clan", "X")));
        assertEquals("Nivel 2/5 · XP 10", str(MembershipMessages.text("view.level", "nivel", 2, "xp", 10)));
        assertEquals("Ya compartes el máximo de 64 claims.", str(MembershipMessages.text("error.limit_reached.claim")));
        assertTrue(str(MembershipMessages.text("confirm.transfer", "jugador", "Ana")).endsWith("confirmar (30 segundos)."));
        assertTrue(str(MembershipMessages.text("ok.deposited", "monto", "1", "total", "2")).contains("Depositaste 1 Pokédólares."));
        assertTrue(str(MembershipMessages.text("confirm.disband", "clan", "X", "banco", "5")).contains("(5 Pokédólares)"));
    }

    @Test
    void numericPlaceholdersFollowLiveSettings() {
        MembershipRules.apply(new ClanSettings(Map.of("founderTaxFreeWeeks", "1", "confirmSeconds", "45",
                "levelSlots", "10,15,20,25,30,40")));
        assertTrue(str(MembershipMessages.text("ok.created", "clan", "X")).endsWith("Disfruta 1 semana sin impuesto."));
        assertEquals("Nivel 2/6 · XP 1", str(MembershipMessages.text("view.level", "nivel", 2, "xp", 1)));
        assertTrue(str(MembershipMessages.text("confirm.transfer", "jugador", "Ana")).endsWith("(45 segundos)."));
        assertEquals(6, MembershipRules.liveExtra().maxLevel());
        MembershipRules.apply(new ClanSettings(Map.of("confirmSeconds", "basura", "founderTaxFreeWeeks", "x")));
        assertEquals(MembershipRules.Extra.DEFAULT, MembershipRules.liveExtra(), "a bad row keeps the defaults");
        MembershipRules.apply(new ClanSettings(Map.of("confirmSeconds", "9999")));
        assertEquals(300, MembershipRules.liveExtra().confirmSeconds(), "clamped to the spec range");
    }

    @Test
    void confirmSecondsSpecRejectsBadValuesWithSpanishRange() {
        SettingSpec s = SettingSpecs.find("confirmSeconds").orElseThrow();
        assertNull(s.check("30"));
        String why = s.check("2");
        assertNotNull(why);
        assertTrue(why.contains("5") && why.contains("300"), why);
        assertNotNull(s.check("abc"));
        assertEquals("30", s.def());
    }

    @Test
    void currencyNameIsAKeyAndHotReloads() throws Exception {
        overlay(Map.of("currency.name", "Cobblecoins"));
        assertTrue(str(MembershipMessages.text("ok.deposited", "monto", "1", "total", "2")).contains("Depositaste 1 Cobblecoins."));
        assertTrue(str(MembershipMessages.text("info.bank", "valor", "9")).contains("9 Cobblecoins"));
    }

    @Test
    void messagePreviewAndMissingReport() {
        List<String> p = MembershipMessages.preview("ok.left");
        assertEquals(2, p.size());
        assertTrue(p.get(1).contains("<tiempo>"), p.toString());
        List<String> live = MembershipMessages.preview("ok.invite_sent");
        assertTrue(live.get(1).contains("5 minutos") && live.get(1).contains("<jugador>"), "live placeholders show their real value: " + live);
        assertTrue(MembershipMessages.preview("no.existe").get(0).startsWith("No existe"));
        List<String> rep = MembershipMessages.missingReport();
        assertTrue(rep.get(0).contains("0 del jar faltan"), rep.toString());
        assertTrue(rep.get(0).contains("0 con marcadores distintos"), rep.toString());
    }

    @Test
    void messagesRejectNonIntegerNumericKeysAndKeepTheOldMap() throws Exception {
        MembershipMessages.prepare(dir).run();
        JsonObject o = LayeredJson.readFile(dir.resolve("messages_es.json"));
        o.addProperty("ph.bar.width", "ancho");
        Files.writeString(dir.resolve("messages_es.json"), ConfigManager.GSON.toJson(o), StandardCharsets.UTF_8);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> MembershipMessages.prepare(dir));
        assertTrue(e.getMessage().contains("ph.bar.width: debe ser un numero entero"), e.getMessage());
        assertEquals("10", MembershipMessages.word("ph.bar.width", "?"), "old value kept");
    }

    // ------------------------------------------------------------------------------------------ C2a weekly texts

    @Test
    void weeklyTextsEqualTheOldSentencesAtDefaults() {
        assertEquals("Ultimo aviso de meta personal: quedan 2 h 15 min para el cierre (domingo 23:59 hora de Chile). "
                + "Necesitas 200 PtC con al menos 40 en dos tipos de mision. Revisa tu progreso en /clan misiones.", AnnounceText.goalReminder(8100));
        assertEquals("Aviso de impuesto: el banco del clan tiene 1.500 y el impuesto proyectado es 20.000. "
                + "Si no alcanza, el clan pasa a gracia y luego se congela. Deposita antes del lunes 00:10 (hora de Chile).", AnnounceText.taxWarning(1500, 20000));
        WeekCalendar cal = new WeekCalendar(ZoneId.of("America/Santiago"));
        long t = cal.at(20261019, java.time.DayOfWeek.SATURDAY, 20, 0);
        assertEquals("Hora Feliz de clanes: los PtC valen x1,5 hasta las 20:00 (hora de Chile). Los topes siguen vigentes.", AnnounceText.happyHour(t, cal, 150));
        assertTrue(AnnounceText.happyHour(t, cal, 200).contains("valen x2 hasta"));
        assertEquals("Recta final de la semana: Rayos lleva 0/0 misiones. Quedan 35 min (cierre domingo 23:59 hora de Chile).",
                AnnounceText.finalStretch("Rayos", List.of(), 2100));
        assertEquals("2 dias", AnnounceText.duration(48 * 3600L));
        assertEquals("35 min", AnnounceText.duration(2100));
        assertEquals("Bronce", AnnounceText.divisionName(Division.BRONZE));
    }

    @Test
    void goalReminderFollowsThePersonalGoalSettings() throws Exception {
        MembershipRules.apply(new ClanSettings(Map.of("personalGoalPtc", "300", "personalGoalMinTypes", "3", "personalGoalPerType", "50")));
        String r = AnnounceText.goalReminder(3600);
        assertTrue(r.contains("Necesitas 300 PtC con al menos 50 en tres tipos de mision."), r);
        overlay(Map.of("week.goal_reminder", "Meta: {meta_ptc} PtC, {tiempo} restantes ({cierre})."));
        assertEquals("Meta: 300 PtC, 1 h 0 min restantes (domingo 23:59 hora de Chile).", AnnounceText.goalReminder(3600));
        overlay(Map.of("week.close_when", "domingo 22:00", "week.goal_reminder", "Cierra {cierre}"));
        assertEquals("Cierra domingo 22:00", AnnounceText.goalReminder(3600));
    }

    @Test
    void weeklyPartialListsDivisionsWithTheCatalogueNames() throws Exception {
        assertTrue(AnnounceText.partial(List.of(), Map.of()).isEmpty());
        overlay(Map.of("division.gold", "Dorada"));
        assertEquals("Dorada", AnnounceText.divisionName(Division.GOLD));
        assertEquals("Dorada", MembershipMessages.division(Division.GOLD));
    }

    @Test
    void valuesInsideArgumentsAreNeverReExpanded() {
        // a clan literally named "{hechas}" must stay literal in the announcement
        String s = MembershipMessages.line("week.final_stretch", "clan", "{hechas}", "hechas", 3, "total", 4, "tiempo", "1 min");
        assertTrue(s.startsWith("Recta final de la semana: {hechas} lleva 3/4"), s);
    }

    // ------------------------------------------------------------------------------------------ C2b/C2c placeholder words

    @Test
    void placeholderWordsDefaultToTheOldOnesAndReload() throws Exception {
        assertEquals("Líder", pv("roleEs", ClanRole.LEADER));
        assertEquals("En gracia", pv("stateEs", ClanState.GRACE));
        assertEquals("Pago pendiente", pv("taxStateEs", ClanState.GRACE));
        assertEquals("", pv("taxStateEs", ClanState.DISBANDED));
        assertEquals("Por solicitud", pv("recruitingEs", Recruiting.REQUEST));
        assertEquals("Oro", pv("divisionEs", Division.GOLD));
        assertEquals("Sin conexión", pv("nodeStateEs", NodeState.DB_DOWN));
        assertEquals("█████░░░░░", bar(50));
        assertEquals("1.234.567", number(1_234_567L));
        assertEquals("-12", number(-12));
        overlay(Map.of("ph.role.leader", "Jefe", "ph.bar.width", "4", "ph.bar.full", "#", "ph.bar.empty", "-", "ph.thousands_sep", ",",
                "ph.countdown", "{d} dias {h}:{m}"));
        assertEquals("Jefe", pv("roleEs", ClanRole.LEADER));
        assertEquals("Miembro", pv("roleEs", ClanRole.MEMBER), "untouched words keep the jar text");
        assertEquals("##--", bar(50));
        assertEquals("1,234,567", number(1_234_567L));
        assertEquals("2 dias 03:04", countdownText(2 * 86400 + 3 * 3600 + 4 * 60));
    }

    private static String pv(String method, Enum<?> arg) throws Exception {
        for (java.lang.reflect.Method m : com.cobblegames.clans.display.PlaceholderValues.class.getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == 1) {
                m.setAccessible(true);
                return (String) m.invoke(null, arg);
            }
        }
        throw new AssertionError(method);
    }

    private static String bar(int pct) throws Exception {
        java.lang.reflect.Method m = com.cobblegames.clans.display.PlaceholderValues.class.getDeclaredMethod("bar", int.class);
        m.setAccessible(true);
        return (String) m.invoke(null, pct);
    }

    private static String number(long n) throws Exception {
        java.lang.reflect.Method m = com.cobblegames.clans.display.PlaceholderValues.class.getDeclaredMethod("number", long.class, String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, n, "");
    }

    private static String countdownText(long seconds) throws Exception {
        java.lang.reflect.Method m = com.cobblegames.clans.display.PlaceholderValues.class.getDeclaredMethod("duration", long.class);
        m.setAccessible(true);
        return (String) m.invoke(null, seconds);
    }

    // ------------------------------------------------------------------------------------------ C2d durations

    @Test
    void durationVariantsMatchTheOldFormattersAndFollowUnitKeys() throws Exception {
        long[] inputs = {0, 1, 59, 60, 61, 300, 3599, 3600, 3660, 86_399, 86_400, 90_000, 259_200, 604_800, 700_000};
        for (long s : inputs) {
            assertEquals(oldShort(s), MembershipRules.formatDuration(s), "short " + s);
            assertEquals(oldAnnounce(s), AnnounceText.duration(s), "announce " + s);
        }
        overlay(Map.of("duration.unit.min", "minutos", "unit.minute.other", "mins"));
        assertEquals("5 minutos", MembershipRules.formatDuration(300));
        assertEquals("35 minutos", AnnounceText.duration(2100));
    }

    private static String oldShort(long seconds) {
        long s = Math.max(0L, seconds);
        if (s < 60L) return s + " s";
        long d = s / 86_400L, h = (s % 86_400L) / 3_600L, m = (s % 3_600L) / 60L;
        if (d > 0) return h > 0 ? d + " d " + h + " h" : d + " d";
        if (h > 0) return m > 0 ? h + " h " + m + " min" : h + " h";
        return m + " min";
    }

    private static String oldAnnounce(long seconds) {
        long s = Math.max(0L, seconds);
        long h = s / 3600L;
        long m = (s % 3600L) / 60L;
        if (h >= 48) return (h / 24) + " dias";
        if (h > 0) return h + " h " + m + " min";
        return Math.max(1L, m) + " min";
    }

    // ------------------------------------------------------------------------------------------ C2e/C2f tags

    @Test
    void everyTagErrorPathResolvesToACatalogueSubKey() {
        Set<String> reserved = Set.of("ADMIN");
        List<Result<?>> errs = new java.util.ArrayList<>();
        errs.add(TagSanitizer.tag(null, reserved, List.of()));
        errs.add(TagSanitizer.tag("A", reserved, List.of()));
        errs.add(TagSanitizer.tag("ABCDEFG", reserved, List.of()));
        errs.add(TagSanitizer.tag("A B", reserved, List.of()));
        errs.add(TagSanitizer.tag("ADMIN", reserved, List.of()));
        errs.add(TagSanitizer.tag("PUTA", reserved, List.of("puta")));
        errs.add(TagSanitizer.clanName(null, reserved, List.of()));
        errs.add(TagSanitizer.clanName("ab", reserved, List.of()));
        errs.add(TagSanitizer.clanName("a".repeat(30), reserved, List.of()));
        errs.add(TagSanitizer.clanName("12345", reserved, List.of()));
        errs.add(TagSanitizer.clanName("Clan $$", reserved, List.of()));
        errs.add(TagSanitizer.clanName("Admin", reserved, List.of()));
        errs.add(TagSanitizer.freeText("a<b", 48));
        errs.add(TagSanitizer.freeText("a".repeat(60), 48));
        errs.add(TagSanitizer.freeText("á", 48));
        int seen = 0;
        for (Result<?> r : errs) {
            if (!(r instanceof Result.Err<?> e)) continue;
            seen++;
            String sub = MembershipRules.detailSub(e.detail());
            assertFalse(sub.isEmpty(), "machine detail expected for " + e.code());
            assertTrue(MembershipMessages.has(e.code().messageKey() + "." + sub), "missing " + e.code().messageKey() + "." + sub);
            assertFalse(str(MembershipMessages.error(e.code(), e.detail())).contains("{"), "unfilled placeholder in " + e.detail());
        }
        assertTrue(seen >= 12, "saw " + seen);
        assertEquals("El tag debe tener entre 2 y 5 caracteres.", str(MembershipMessages.error(ErrorCode.INVALID_TAG, "length:2-5")));
        assertEquals("El nombre debe tener entre 3 y 16 caracteres.", str(MembershipMessages.error(ErrorCode.INVALID_NAME, "length:3-16")));
        assertEquals("El texto es demasiado largo (máximo 48 caracteres).", str(MembershipMessages.error(ErrorCode.INVALID_NAME, "text_long:48")));
        assertEquals("Podrás cambiar el tag de nuevo en 7 d.", str(MembershipMessages.error(ErrorCode.COOLDOWN, "tag:604800")));
        assertTrue(str(MembershipMessages.error(ErrorCode.INVALID_TAG, "color_unknown:rojo2")).startsWith("Color desconocido: rojo2."));
        assertEquals("Ese tag no está permitido.", str(MembershipMessages.error(ErrorCode.BAD_WORD, "tag")));
    }

    @Test
    void contrastReasonsUseCatalogueKeys() throws Exception {
        assertEquals("contrast_dark:#000000", ContrastCheck.reasonKey(0x000000));
        assertTrue(ContrastCheck.reasonKey(0xFFFFFF).startsWith("contrast_light:"));
        assertTrue(ContrastCheck.reasonKey(0x888888).startsWith("contrast_frozen:"));
        assertEquals("", ContrastCheck.reasonKey(0xFF5555));
        assertEquals("El color #000000 es demasiado oscuro para leerse en el chat.", ContrastCheck.reasonEs(0x000000));
        assertEquals("El color #000000 es demasiado oscuro para leerse en el chat.", str(MembershipMessages.error(ErrorCode.INVALID_TAG, "contrast_dark:#000000")));
        overlay(Map.of("error.invalid_tag.contrast_dark", "!Demasiado oscuro: {valor}"));
        assertEquals("Demasiado oscuro: #000000", ContrastCheck.reasonEs(0x000000));
    }

    @Test
    void lockReasonsKeepTheOldTextAndFollowTheCatalogue() throws Exception {
        TagCatalog.Item both = new TagCatalog.Item("x", "color", 4, 3, "#ff0000");
        TagCatalog.Item lvl = new TagCatalog.Item("y", "color", 4, 1, "#ff0000");
        TagCatalog.Item rank = new TagCatalog.Item("z", "color", 1, 5, "#ff0000");
        assertEquals("Requiere nivel 4 de clan y rango Elite del líder", TagPolicy.lockReason(both, 1, 1).orElseThrow());
        assertEquals("Requiere nivel 4 de clan", TagPolicy.lockReason(lvl, 1, 1).orElseThrow());
        assertEquals("Requiere rango Leyenda del líder", TagPolicy.lockReason(rank, 5, 1).orElseThrow());
        assertTrue(TagPolicy.lockReason(both, 4, 3).isEmpty());
        overlay(Map.of("tag.rank.3", "Elite+", "tag.lock.level", "Necesitas nivel {nivel}"));
        assertEquals("Necesitas nivel 4", TagPolicy.lockReason(lvl, 1, 1).orElseThrow());
        assertEquals("Requiere nivel 4 de clan y rango Elite+ del líder", TagPolicy.lockReason(both, 1, 1).orElseThrow());
    }

    // ------------------------------------------------------------------------------------------ C2g/C2h

    @Test
    void labelsFallBackToTheOldBehaviourAndOverride() throws Exception {
        assertEquals("Rank 1", MembershipMessages.label("prize.kind.", "RANK_1", "x"));
        assertEquals("pending", MembershipMessages.label("prize.state.", "pending", "x"));
        assertEquals("zzz", MembershipMessages.label("prize.kind.", "NUEVO", "zzz"), "unknown kind keeps the caller fallback");
        assertEquals("-", MembershipMessages.word("value.none", "?"));
        assertEquals("claim en 10, 20", MembershipMessages.line("claim.default_label", "x", 10, "z", 20));
        assertEquals("/clan aceptar Rayos", MembershipMessages.line("click.accept", "clan", "Rayos"));
        assertEquals("/clan solicitar \"Rayos\"", MembershipMessages.line("click.request", "clan", "Rayos"));
        overlay(Map.of("prize.kind.RANK_1", "Puesto 1", "click.accept", "/clan unirse {clan}", "value.none", "(nada)"));
        assertEquals("Puesto 1", MembershipMessages.label("prize.kind.", "RANK_1", "x"));
        assertEquals("/clan unirse Rayos", MembershipMessages.line("click.accept", "clan", "Rayos"));
        assertEquals("(nada)", MembershipMessages.word("value.none", "?"));
    }

    @Test
    void divisionKeysCoverEveryEnumAndNoEnglishNameReachesPlayers() {
        for (Division d : Division.values()) {
            String n = MembershipMessages.division(d);
            assertFalse(n.equalsIgnoreCase(d.name()), n);
            assertTrue(MembershipMessages.has("division." + d.name().toLowerCase()));
        }
        assertEquals("global", MembershipMessages.word("division.global", "?"));
    }

    // ------------------------------------------------------------------------------------------ key scan

    @Test
    void everyLiteralKeyUsedInJavaExistsInTheBundledCatalogue() throws Exception {
        Path root = Path.of("src/main/java");
        if (!Files.isDirectory(root)) return; // other working directory
        Pattern p = Pattern.compile("MembershipMessages\\.(?:text|plain|line|word|has|intWord|label)\\(\\s*\"([A-Za-z0-9_.]+)\"(?:\\s*,\\s*\"([A-Za-z0-9_.]*)\")?");
        Map<String, String> bundled = MembershipMessages.bundled();
        List<String> missing = new java.util.ArrayList<>();
        try (var files = Files.walk(root)) {
            for (Path f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                Matcher m = p.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    String key = m.group(1);
                    if (key.endsWith(".")) continue;
                    if (!bundled.containsKey(key)) missing.add(f.getFileName() + ": " + key);
                }
            }
        }
        assertTrue(missing.isEmpty(), "keys used in Java but absent from lang/*.json: " + missing);
    }

    @Test
    void bundledTextsHaveBalancedBracesAndNoSectionSign() {
        for (Map.Entry<String, String> e : MembershipMessages.bundled().entrySet()) {
            String v = e.getValue();
            assertFalse(v.contains("§"), e.getKey());
            int depth = 0;
            for (char ch : v.toCharArray()) { if (ch == '{') depth++; else if (ch == '}') depth--; assertTrue(depth >= 0 && depth <= 1, e.getKey()); }
            assertEquals(0, depth, e.getKey());
        }
    }
}
