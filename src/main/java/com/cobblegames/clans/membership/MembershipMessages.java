package com.cobblegames.clans.membership;

import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.LayeredJson;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Recruiting;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Spanish catalogue (C1). The jar ships lang/membership_es.json + lang/commands_es.json as the BUNDLED defaults; the owner edits
 * {@code config/RiskersClans/messages_es.json}, which overlays them key by key and is hot-reloadable ({@code /clanadmin recargar}, participant
 * {@code messages}). Our own template text is styled by its first character ({@code ! + * ~}, colours in {@code _styles}); every
 * {placeholder} value is inserted as a LITERAL Text, never parsed (so a clan name, motto or request message cannot inject click/hover events or
 * staff badge glyphs, design 5.2). No section sign anywhere.
 *
 * <p>The class starts with the bundled map (classpath resources only, no disk file); the disk overlay is read on the DB thread by
 * {@link #prepare}. A bad file throws and the previous catalogue stays.
 */
public final class MembershipMessages {
    private MembershipMessages() {}

    /** Rendering styles ({@code _styles}). RGB ints; the defaults equal the vanilla Formatting colours used before the catalogue was data. */
    public record Styles(int error, int ok, int warn, int muted, int base, int value) {
        public static final Styles DEFAULT = new Styles(0xFF5555, 0x55FF55, 0xFFFF55, 0xAAAAAA, 0xFFFFFF, 0x55FFFF);
    }

    /** Immutable catalogue + styles, swapped as one volatile reference so a render never mixes two versions. */
    private record Loaded(Map<String, String> map, Styles styles) {}

    public static final String FILE = "messages_es.json";
    private static final String[] BUNDLED = {"/lang/membership_es.json", "/lang/commands_es.json", "/lang/texts_es.json"};

    private static volatile Loaded loaded = new Loaded(Map.copyOf(bundled()), Styles.DEFAULT);

    /** The jar-shipped catalogue (membership + commands files merged). */
    public static Map<String, String> bundled() {
        Map<String, String> m = new HashMap<>();
        for (String file : BUNDLED) {
            try {
                JsonObject o = LayeredJson.readResource(MembershipMessages.class, file);
                for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                    if (e.getValue().isJsonPrimitive() && !LayeredJson.isMeta(e.getKey())) m.put(e.getKey(), e.getValue().getAsString());
                }
            } catch (Exception ignored) {
                // a missing bundled file leaves keys absent; the key itself is the last-resort text
            }
        }
        return m;
    }

    /** Keys whose value is read as an integer (a text here would silently use the default, so the reload rejects it). */
    private static final Set<String> INT_KEYS = Set.of("notice.max", "ph.bar.width", "claim.label_max");

    public static final String DEFAULTS_FILE = "messages_es.defaults.json";

    /**
     * Content of a NEW messages_es.json: metadata and styles only. The file is an OVERLAY that holds just the owner's edits, so a newer jar's
     * improved texts reach every key the owner never touched. The full list of keys is in {@link #DEFAULTS_FILE} (rewritten from the jar on
     * every reload; copy the keys you want to change into messages_es.json).
     */
    public static JsonObject defaultFile() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Solo pon aqui las claves que quieras cambiar (copialas de messages_es.defaults.json). Lo que falta usa el texto del jar, que se actualiza con cada version. Claves nuevas como help.line.8 se anaden solas al ayuda.");
        JsonObject st = new JsonObject();
        st.addProperty("!", "#FF5555");
        st.addProperty("+", "#55FF55");
        st.addProperty("*", "#FFFF55");
        st.addProperty("~", "#AAAAAA");
        st.addProperty("default", "#FFFFFF");
        st.addProperty("value", "#55FFFF");
        o.add("_styles", st);
        return o;
    }

    /** The reference file: every bundled key with its current jar text. Read-only for the owner (overwritten on reload). */
    public static JsonObject referenceFile() {
        JsonObject o = new JsonObject();
        o.addProperty("_help", "Referencia generada por el jar (se sobrescribe en cada recarga). No la edites: copia las claves a messages_es.json.");
        new TreeMap<>(bundled()).forEach(o::addProperty);
        return o;
    }

    /** Test hook: back to the bundled catalogue. */
    public static void reload() { loaded = new Loaded(Map.copyOf(bundled()), Styles.DEFAULT); }

    /** Current key set (for /clanadmin mensajes faltantes and tests). */
    public static Set<String> keys() { return loaded.map().keySet(); }

    /**
     * ReloadParticipant body, DB thread (reads disk). Writes messages_es.json when missing, overlays it on the bundled map and validates.
     * Throws (Spanish message) on a bad file so the caller keeps the old catalogue; warnings go to {@link ConfigManager#note}.
     */
    public static Runnable prepare(Path configDir) throws Exception {
        Path f = configDir.resolve(FILE);
        if (!Files.exists(f)) {
            Files.createDirectories(configDir);
            ConfigManager.writeAtomic(f, ConfigManager.GSON.toJson(defaultFile()));
        }
        String ref = ConfigManager.GSON.toJson(referenceFile());
        Path refFile = configDir.resolve(DEFAULTS_FILE);
        try {
            if (!Files.exists(refFile) || !ref.equals(Files.readString(refFile, java.nio.charset.StandardCharsets.UTF_8))) ConfigManager.writeAtomic(refFile, ref);
        } catch (java.io.IOException io) {
            ConfigManager.note("AVISO messages: no se pudo escribir " + DEFAULTS_FILE + " (" + io.getMessage() + ")");
        }
        JsonObject disk = LayeredJson.readFile(f);
        Map<String, String> base = bundled();
        List<String> errors = new ArrayList<>();
        Map<String, String> merged = new HashMap<>(base);
        for (Map.Entry<String, JsonElement> e : disk.entrySet()) {
            String k = e.getKey();
            if (LayeredJson.isMeta(k)) continue;
            if (!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isString()) { errors.add(k + ": debe ser texto"); continue; }
            String v = e.getValue().getAsString();
            if (v.indexOf('§') >= 0) errors.add(k + ": contiene el signo de seccion");
            int depth = 0;
            boolean bad = false;
            for (char ch : v.toCharArray()) {
                if (ch == '{') depth++;
                else if (ch == '}') depth--;
                if (depth < 0 || depth > 1) { bad = true; break; }
            }
            if (bad || depth != 0) errors.add(k + ": llaves {} desbalanceadas");
            if (INT_KEYS.contains(k)) {
                try { Integer.parseInt(v.trim()); } catch (NumberFormatException nfe) { errors.add(k + ": debe ser un numero entero"); }
            }
            merged.put(k, v);
        }
        Styles styles = parseStyles(disk.get("_styles"), errors);
        if (!errors.isEmpty()) {
            throw new IllegalStateException(String.join("; ", errors.subList(0, Math.min(5, errors.size())))
                    + (errors.size() > 5 ? " (+" + (errors.size() - 5) + " mas)" : ""));
        }
        int custom = 0;
        List<String> unknownKeys = new ArrayList<>();
        for (String k : disk.keySet()) {
            if (LayeredJson.isMeta(k)) continue;
            if (!base.containsKey(k)) unknownKeys.add(k);
            else if (!base.get(k).equals(merged.get(k))) custom++;
        }
        List<String> warns = new ArrayList<>();
        for (Map.Entry<String, String> e : merged.entrySet()) {
            String def = base.get(e.getKey());
            if (def == null || def.equals(e.getValue())) continue;
            if (!placeholders(def).equals(placeholders(e.getValue()))) warns.add(e.getKey());
        }
        ConfigManager.note("OK messages: " + merged.size() + " claves, " + custom + " personalizadas");
        if (!unknownKeys.isEmpty()) {
            Collections.sort(unknownKeys);
            ConfigManager.note("AVISO messages: claves que el jar no usa (error de escritura?): " + String.join(", ", unknownKeys.subList(0, Math.min(8, unknownKeys.size()))));
        }
        if (!warns.isEmpty()) {
            Collections.sort(warns);
            ConfigManager.note("AVISO messages: placeholders distintos al defecto en " + String.join(", ", warns.subList(0, Math.min(8, warns.size()))));
        }
        Loaded next = new Loaded(Map.copyOf(merged), styles);
        return () -> loaded = next;
    }

    private static Set<String> placeholders(String tpl) {
        Set<String> out = new TreeSet<>();
        int i = 0;
        while (i < tpl.length()) {
            int o = tpl.indexOf('{', i);
            int c = o < 0 ? -1 : tpl.indexOf('}', o);
            if (o < 0 || c < 0) break;
            out.add(tpl.substring(o + 1, c));
            i = c + 1;
        }
        return out;
    }

    private static Styles parseStyles(JsonElement el, List<String> errors) {
        if (el == null || !el.isJsonObject()) return Styles.DEFAULT;
        JsonObject o = el.getAsJsonObject();
        Styles d = Styles.DEFAULT;
        return new Styles(color(o, "!", d.error(), errors), color(o, "+", d.ok(), errors), color(o, "*", d.warn(), errors),
                color(o, "~", d.muted(), errors), color(o, "default", d.base(), errors), color(o, "value", d.value(), errors));
    }

    private static int color(JsonObject o, String key, int def, List<String> errors) {
        JsonElement e = o.get(key);
        if (e == null) return def;
        String s = e.isJsonPrimitive() ? e.getAsString().trim() : "";
        if (!s.matches("#[0-9a-fA-F]{6}")) { errors.add("_styles." + key + ": color invalido (usa #RRGGBB)"); return def; }
        return Integer.parseInt(s.substring(1), 16);
    }

    private static MutableText colored(String s, int rgb) {
        MutableText t = Text.literal(s);
        for (Formatting f : Formatting.values()) {
            // a colour equal to a vanilla one keeps the vanilla serialisation (identical output at the defaults)
            if (f.isColor() && f.getColorValue() != null && f.getColorValue() == rgb) return t.formatted(f);
        }
        return t.styled(st -> st.withColor(rgb));
    }

    /** Template of a key; while the real-time XP mode is effective a K.live variant (if the catalogue has one) replaces K. */
    private static String tpl(Map<String, String> map, String key) {
        if (com.cobblegames.clans.xp.LiveXpState.effective()) {
            String v = map.get(key + ".live");
            if (v != null) return v;
        }
        return map.getOrDefault(key, key);
    }

    /** Raw template text of a key (no styling, no substitution); the key itself when absent. */
    public static String template(String key) { return loaded.map().getOrDefault(key, key); }

    public static boolean has(String key) { return loaded.map().containsKey(key); }

    /** Styled Text. kv = alternating placeholder name and value ({@link Text} values are appended as they are). */
    public static MutableText text(String key, Object... kv) {
        Loaded l = loaded;
        String tpl = tpl(l.map(), key);
        int base = l.styles().base();
        if (!tpl.isEmpty()) {
            switch (tpl.charAt(0)) {
                case '!' -> { base = l.styles().error(); tpl = tpl.substring(1); }
                case '+' -> { base = l.styles().ok(); tpl = tpl.substring(1); }
                case '*' -> { base = l.styles().warn(); tpl = tpl.substring(1); }
                case '~' -> { base = l.styles().muted(); tpl = tpl.substring(1); }
                default -> { }
            }
        }
        Map<String, Object> args = args(kv);
        MutableText out = Text.empty();
        int i = 0;
        while (i < tpl.length()) {
            int open = tpl.indexOf('{', i);
            int close = open < 0 ? -1 : tpl.indexOf('}', open);
            if (open < 0 || close < 0) {
                out.append(colored(tpl.substring(i), base));
                break;
            }
            if (open > i) out.append(colored(tpl.substring(i, open), base));
            String name = tpl.substring(open + 1, close);
            Object v = args.get(name);
            if (v instanceof Text t) out.append(t);
            else if (v != null) out.append(colored(String.valueOf(v), l.styles().value()));
            else out.append(colored("{" + name + "}", base));
            i = close + 1;
        }
        return out;
    }

    /**
     * TAB legacy string ({@code &#RRGGBB} runs, {@code &0-9a-f} colours, {@code &l/&o/&n/&m/&k/&r}) as Text, so a chat preview shows the
     * tag in its real colours (0.1.3: /clan tag probar printed the plain text in the value colour, a gold draft looked aqua).
     */
    public static MutableText legacy(String s) {
        MutableText out = Text.empty();
        if (s == null || s.isEmpty()) return out;
        net.minecraft.text.Style style = net.minecraft.text.Style.EMPTY.withColor(0xFFFFFF);
        StringBuilder run = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '&' && s.charAt(i + 1) == '#' && isHex(s, i + 2, 6)) {
                flush(out, run, style);
                style = net.minecraft.text.Style.EMPTY.withColor(Integer.parseInt(s.substring(i + 2, i + 8), 16));
                i += 8;
                continue;
            }
            if (ch == '&' && i + 1 < s.length()) {
                net.minecraft.util.Formatting f = net.minecraft.util.Formatting.byCode(Character.toLowerCase(s.charAt(i + 1)));
                if (f != null) {
                    flush(out, run, style);
                    style = f == net.minecraft.util.Formatting.RESET ? net.minecraft.text.Style.EMPTY.withColor(0xFFFFFF)
                            : f.isColor() ? net.minecraft.text.Style.EMPTY.withColor(f) : style.withFormatting(f);
                    i += 2;
                    continue;
                }
            }
            run.append(ch);
            i++;
        }
        flush(out, run, style);
        return out;
    }

    private static boolean isHex(String s, int from, int n) {
        if (from + n > s.length()) return false;
        for (int k = from; k < from + n; k++) if (Character.digit(s.charAt(k), 16) < 0) return false;
        return true;
    }

    private static void flush(MutableText out, StringBuilder run, net.minecraft.text.Style style) {
        if (run.length() == 0) return;
        out.append(Text.literal(run.toString()).setStyle(style));
        run.setLength(0);
    }

    /** Literal text in the muted style (a value that must not get the highlighted value colour). */
    public static MutableText muted(String s) { return colored(s, loaded.styles().muted()); }

    /** Unstyled string for clan_notices bodies (shown later as literal Text). */
    public static String plain(String key, Object... kv) {
        String tpl = tpl(loaded.map(), key);
        if (!tpl.isEmpty() && "!+*~".indexOf(tpl.charAt(0)) >= 0) tpl = tpl.substring(1);
        for (Map.Entry<String, Object> e : args(kv).entrySet()) {
            tpl = tpl.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
        }
        int max = noticeMax();
        return tpl.length() > max ? tpl.substring(0, max) : tpl;
    }

    /** Clip of stored notice text: {@code notice.max} (default 250), never above the 256-char column. */
    static int noticeMax() {
        try { return Math.max(20, Math.min(256, Integer.parseInt(loaded.map().getOrDefault("notice.max", "250").trim()))); }
        catch (NumberFormatException e) { return 250; }
    }

    /** error.&lt;code&gt;.&lt;sub&gt; then error.&lt;code&gt;. Detail is "sub" or "sub:arg" (arg is seconds for cooldown subs). */
    public static MutableText error(ErrorCode code, String detail) {
        Map<String, String> catalog = loaded.map();
        String base = code.messageKey();
        String sub = MembershipRules.detailSub(detail);
        String arg = MembershipRules.detailArg(detail);
        String key = !sub.isEmpty() && catalog.containsKey(base + "." + sub) ? base + "." + sub : base;
        if (!catalog.containsKey(key)) key = "error.internal";
        long secs = 0;
        try { secs = Long.parseLong(arg); } catch (NumberFormatException ignored) { }
        String min = "", max = "";
        int dash = arg.indexOf('-');
        if (dash > 0 && dash < arg.length() - 1) { min = arg.substring(0, dash); max = arg.substring(dash + 1); }
        else if (!arg.isEmpty() && arg.chars().allMatch(Character::isDigit)) max = arg;
        return text(key, "tiempo", MembershipRules.formatDuration(secs), "valor", arg, "min", min, "max", max);
    }

    // ---------------------------------------------------------------- C2 helpers (all read the volatile catalogue, no IO)

    /** Raw catalogue word (no style, no placeholders, never clipped); fallback when the key is absent. */
    public static String word(String key, String fallback) {
        if (com.cobblegames.clans.xp.LiveXpState.effective()) {
            String v = loaded.map().get(key + ".live");
            if (v != null) return v;
        }
        return loaded.map().getOrDefault(key, fallback);
    }

    /** Integer catalogue value clamped to [lo, hi]; a bad value gives def. */
    public static int intWord(String key, int def, int lo, int hi) {
        try { return Math.max(lo, Math.min(hi, Integer.parseInt(loaded.map().getOrDefault(key, "").trim()))); }
        catch (NumberFormatException e) { return def; }
    }

    /** Plain unclipped line (announcements, staff alerts): style prefix stripped, live args + kv substituted. */
    public static String line(String key, Object... kv) {
        String tpl = tpl(loaded.map(), key);
        if (!tpl.isEmpty() && "!+*~".indexOf(tpl.charAt(0)) >= 0) tpl = tpl.substring(1);
        return fill(tpl, args(kv));
    }

    /** Single-pass substitution: a value that itself contains {x} is never re-expanded. */
    private static String fill(String tpl, Map<String, Object> args) {
        StringBuilder sb = new StringBuilder(tpl.length() + 32);
        int i = 0;
        while (i < tpl.length()) {
            int open = tpl.indexOf('{', i);
            int close = open < 0 ? -1 : tpl.indexOf('}', open);
            if (open < 0 || close < 0) { sb.append(tpl, i, tpl.length()); break; }
            sb.append(tpl, i, open);
            String name = tpl.substring(open + 1, close);
            Object v = args.get(name);
            sb.append(v != null ? String.valueOf(v) : "{" + name + "}");
            i = close + 1;
        }
        return sb.toString();
    }

    /**
     * /clanadmin mensajes: one line with the raw template and one with the plain rendering using "&lt;nombre&gt;" as sample value of every
     * placeholder the call site would fill (live ones such as {ttl_invitacion} show their real value). Memory only.
     */
    public static List<String> preview(String key) {
        String tpl = loaded.map().get(key);
        if (tpl == null) return List.of("No existe la clave " + key + " (usa /clanadmin mensajes faltantes o mira messages_es.defaults.json)");
        Object[] kv = placeholders(tpl).stream().flatMap(p -> java.util.stream.Stream.of((Object) p, "<" + p + ">")).toArray();
        Map<String, Object> live = liveArgs();
        List<Object> sample = new ArrayList<>();
        for (int i = 0; i < kv.length; i += 2) if (!live.containsKey(String.valueOf(kv[i]))) { sample.add(kv[i]); sample.add(kv[i + 1]); }
        return List.of(key + " = " + tpl, "Se ve asi: " + line(key, sample.toArray()));
    }

    /**
     * /clanadmin mensajes faltantes: jar keys absent from the active catalogue (a bad merge) and keys whose {placeholders} differ from the jar
     * text (the call site would print them raw). Reads the bundled jar resources: call on the DB executor.
     */
    public static List<String> missingReport() {
        Map<String, String> base = bundled();
        Map<String, String> cur = loaded.map();
        List<String> missing = new ArrayList<>(), drift = new ArrayList<>();
        for (Map.Entry<String, String> e : new TreeMap<>(base).entrySet()) {
            String now = cur.get(e.getKey());
            if (now == null) missing.add(e.getKey());
            else if (!placeholders(e.getValue()).equals(placeholders(now))) drift.add(e.getKey());
        }
        List<String> out = new ArrayList<>();
        out.add("Mensajes: " + cur.size() + " claves activas, " + missing.size() + " del jar faltan, " + drift.size() + " con marcadores distintos al jar");
        if (!missing.isEmpty()) out.add("Faltan: " + String.join(", ", missing.subList(0, Math.min(20, missing.size()))));
        if (!drift.isEmpty()) out.add("Marcadores distintos: " + String.join(", ", drift.subList(0, Math.min(20, drift.size()))));
        return out;
    }

    /** Label prefix + id from the catalogue, else fallback. */
    public static String label(String prefix, String id, String fallback) { return loaded.map().getOrDefault(prefix + id, fallback); }

    /** Spanish division name (one source for chat, announcements and placeholders). */
    public static String division(com.cobblegames.clans.model.Division d) {
        return word("division." + d.name().toLowerCase(java.util.Locale.ROOT), switch (d) { case BRONZE -> "Bronce"; case SILVER -> "Plata"; case GOLD -> "Oro"; });
    }

    /** Terse duration: "3 d 4 h", "5 min", "30 s" (unit words from duration.unit.*). */
    public static String durationShort(long seconds) {
        long s = Math.max(0L, seconds);
        String ud = word("duration.unit.d", "d"), uh = word("duration.unit.h", "h"), um = word("duration.unit.min", "min"), us = word("duration.unit.s", "s");
        if (s < 60L) return s + " " + us;
        long d = s / 86_400L, h = (s % 86_400L) / 3_600L, m = (s % 3_600L) / 60L;
        if (d > 0) return h > 0 ? d + " " + ud + " " + h + " " + uh : d + " " + ud;
        if (h > 0) return m > 0 ? h + " " + uh + " " + m + " " + um : h + " " + uh;
        return m + " " + um;
    }

    /** Announcement duration: "2 h 15 min", "35 min", "N dias" from 48 h. */
    public static String durationAnnounce(long seconds) {
        long s = Math.max(0L, seconds);
        long h = s / 3600L;
        long m = (s % 3600L) / 60L;
        String uh = word("duration.unit.h", "h"), um = word("duration.unit.min", "min");
        if (h >= 48) return (h / 24) + " " + word("duration.announce.days", "dias");
        if (h > 0) return h + " " + uh + " " + m + " " + um;
        return Math.max(1L, m) + " " + um;
    }

    private static String unitWord(String unit, long n, String one, String other) {
        return word("unit." + unit + (n == 1 ? ".one" : ".other"), n == 1 ? one : other);
    }

    /** Number in words for small counts ("dos"), else the digits. */
    public static String numberWord(long n) { return word("num.word." + n, String.valueOf(n)); }

    public static String role(ClanRole r) { return plain("role." + r.name().toLowerCase(java.util.Locale.ROOT)); }
    public static String recruiting(Recruiting r) { return plain("recruiting." + r.name().toLowerCase(java.util.Locale.ROOT)); }
    public static String state(ClanState s) { return plain("state." + s.name().toLowerCase(java.util.Locale.ROOT)); }

    /**
     * Placeholders every template may use without the call site passing them: the live rule values (so "dentro de {espera_disolucion}" always
     * matches {@code /clanadmin config disbandDelayHours}). Explicit call-site args win.
     */
    private static Map<String, Object> liveArgs() {
        MembershipRules.Params p = MembershipRules.live();
        Map<String, Object> m = new HashMap<>();
        m.put("ttl_invitacion", spanish(p.inviteTtlS()));
        m.put("max_oficiales", p.maxOfficers());
        m.put("espera_disolucion", spanish(p.disbandDelayS()));
        m.put("tiempo_inactivo", spanish(p.inactiveLeaderS()));
        m.put("tiempo_oficial", spanish(p.officerEligibleS()));
        m.put("ventana_reclamo", spanish(p.reclaimWindowS()));
        MembershipRules.Extra x = MembershipRules.liveExtra();
        m.put("moneda", word("currency.name", "Pokédólares"));
        m.put("max_claims", com.cobblegames.clans.config.LiveRules.get().claimsMaxPerOwner());
        m.put("semanas_gratis", x.founderWeeks() == 1 ? "1 semana" : x.founderWeeks() + " semanas");
        m.put("nivel_max", x.maxLevel());
        m.put("segundos", x.confirmSeconds());
        m.put("meta_ptc", x.goalPtc());
        m.put("min_tipos", numberWord(x.goalMinTypes()));
        m.put("por_tipo", x.goalPerType());
        m.put("cierre", word("week.close_when", "domingo 23:59 hora de Chile"));
        int closeMin = com.cobblegames.clans.config.LiveRules.get().weekCloseDelayMin();
        m.put("reset", closeMin == 10 ? word("week.reset_when", "lunes 00:10") : String.format("lunes %02d:%02d", closeMin / 60, closeMin % 60));   // follows weekCloseDelayMinutes
        return m;
    }

    /** "5 minutos", "3 dias", "36 horas": prose for message text (formatDuration is the terse chat form). */
    static String spanish(long secs) {
        long s = Math.max(0L, secs);
        if (s >= 86_400L && s % 86_400L == 0) { long d = s / 86_400L; return d + " " + unitWord("day", d, "día", "días"); }
        if (s >= 3_600L && s % 3_600L == 0) { long h = s / 3_600L; return h + " " + unitWord("hour", h, "hora", "horas"); }
        if (s >= 60L && s % 60L == 0) { long m = s / 60L; return m + " " + unitWord("minute", m, "minuto", "minutos"); }
        if (s < 60L) return s + " " + unitWord("second", s, "segundo", "segundos");
        return MembershipRules.formatDuration(s);
    }

    private static Map<String, Object> args(Object[] kv) {
        Map<String, Object> m = liveArgs();
        if (kv != null) for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }
}
