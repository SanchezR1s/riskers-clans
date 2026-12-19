package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.config.LayeredJson;
import com.cobblegames.clans.config.ReloadParticipant;
import com.cobblegames.clans.membership.MembershipMessages;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * C7: announcements.json, the weekly announcement schedule as data. An OVERLAY on {@link #defaults()} (the jar), merged key by key, so
 * {@code {"events": {"fri_tax": {"enabled": false}}}} turns one event off and a new id under {@code events} adds one. Immutable; the
 * announcer reads the current instance through one volatile reference. Pure: no Minecraft classes.
 *
 * <p>Each event has a {@code kind} that selects the handler (partial = top clans per division, goal = personal goal reminder, tax = tax warning
 * for clans short of the projected tax, final = final stretch, text = just {@code messageKey}), a {@code day}/{@code time} (hora de Chile), an
 * {@code audience} (broadcast, clan, clan_leaders = leaders and officers of the clan, staff) and a {@code style} (colour name or #RRGGBB). The
 * happy hour announcement follows the {@code happyHourWindows} setting (its times cannot desync), only {@code happy.enabled/style} are here.
 */
public record AnnouncementsConfig(int windowSeconds, int checkSeconds, int topPerDivision, Happy happy, Map<String, Event> events) {

    public record Happy(boolean enabled, String style) {}

    public record Event(String id, boolean enabled, String kind, DayOfWeek day, int hour, int minute, String audience, String messageKey, String style) {}

    public static final String FILE = "announcements.json";
    public static final String DEFAULTS_FILE = "announcements.defaults.json";
    public static final int MAX_EVENTS = 32;
    static final List<String> KINDS = List.of("partial", "goal", "tax", "final", "text");
    static final List<String> AUDIENCES = List.of("broadcast", "clan", "clan_leaders", "staff");
    static final Pattern ID = Pattern.compile("[a-z0-9_]{1,32}");
    static final Pattern TIME = Pattern.compile("([01]?\\d|2[0-3]):([0-5]\\d)");
    static final Pattern HEX = Pattern.compile("#[0-9a-fA-F]{6}");
    static final List<String> COLOURS = List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "dark_gray",
            "blue", "green", "aqua", "red", "light_purple", "yellow", "white");

    private static Event ev(String id, String kind, DayOfWeek d, int h, int m, String audience, String key, String style) {
        return new Event(id, true, kind, d, h, m, audience, key, style);
    }

    /** The behaviour the announcer had before the file existed. */
    public static AnnouncementsConfig defaults() {
        Map<String, Event> e = new LinkedHashMap<>();
        e.put("wed_partial", ev("wed_partial", "partial", DayOfWeek.WEDNESDAY, 20, 0, "broadcast", "", "gold"));
        e.put("fri_goal", ev("fri_goal", "goal", DayOfWeek.FRIDAY, 20, 0, "clan", "", "yellow"));
        e.put("fri_tax", ev("fri_tax", "tax", DayOfWeek.FRIDAY, 20, 2, "clan_leaders", "", "red"));
        e.put("sat_tax", ev("sat_tax", "tax", DayOfWeek.SATURDAY, 18, 0, "clan_leaders", "", "red"));
        e.put("sun_tax", ev("sun_tax", "tax", DayOfWeek.SUNDAY, 18, 0, "clan_leaders", "", "red"));
        e.put("sun_final", ev("sun_final", "final", DayOfWeek.SUNDAY, 20, 0, "clan", "", "aqua"));
        return new AnnouncementsConfig(600, 30, 3, new Happy(true, "light_purple"), java.util.Collections.unmodifiableMap(e));
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("windowSeconds", windowSeconds);
        o.addProperty("checkSeconds", checkSeconds);
        o.addProperty("topPerDivision", topPerDivision);
        JsonObject h = new JsonObject();
        h.addProperty("enabled", happy.enabled());
        h.addProperty("style", happy.style());
        o.add("happy", h);
        JsonObject es = new JsonObject();
        for (Event x : events.values()) {
            JsonObject j = new JsonObject();
            j.addProperty("enabled", x.enabled());
            j.addProperty("kind", x.kind());
            j.addProperty("day", x.day().name().substring(0, 3));
            j.addProperty("time", String.format(Locale.ROOT, "%02d:%02d", x.hour(), x.minute()));
            j.addProperty("audience", x.audience());
            if (!x.messageKey().isEmpty()) j.addProperty("messageKey", x.messageKey());
            j.addProperty("style", x.style());
            es.add(x.id(), j);
        }
        o.add("events", es);
        return o;
    }

    public static JsonObject overlayTemplate() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Solo pon aqui lo que quieras cambiar (el modelo completo esta en announcements.defaults.json). Ejemplo: {\"events\": {\"fri_tax\": {\"enabled\": false}}} apaga un aviso; un id nuevo bajo events anade uno (kind \"text\" + messageKey de messages_es.json). La hora feliz sigue al ajuste happyHourWindows.");
        return o;
    }

    /** Parses and validates the merged object; throws IllegalArgumentException with the Spanish problem list. */
    public static AnnouncementsConfig parse(JsonObject o) {
        List<String> p = new ArrayList<>();
        AnnouncementsConfig d = defaults();
        int window = num(o, "windowSeconds", d.windowSeconds, 60, 3600, p);
        int check = num(o, "checkSeconds", d.checkSeconds, 5, 300, p);
        int top = num(o, "topPerDivision", d.topPerDivision, 1, 10, p);
        if (check * 2 > window) p.add("checkSeconds debe ser como mucho la mitad de windowSeconds (si no, un aviso podria saltarse)");
        boolean happyOn = d.happy.enabled();
        String happyStyle = d.happy.style();
        if (o.has("happy")) {
            if (!o.get("happy").isJsonObject()) p.add("happy debe ser un objeto");
            else {
                JsonObject h = o.getAsJsonObject("happy");
                if (h.has("enabled")) { try { happyOn = h.get("enabled").getAsBoolean(); } catch (RuntimeException e) { p.add("happy.enabled debe ser true o false"); } }
                if (h.has("style")) happyStyle = style(h.get("style"), "happy.style", p, happyStyle);
            }
        }
        Map<String, Event> events = new LinkedHashMap<>();
        if (o.has("events")) {
            if (!o.get("events").isJsonObject()) p.add("events debe ser un objeto (id -> evento)");
            else {
                for (var en : o.getAsJsonObject("events").entrySet()) {
                    if (LayeredJson.isMeta(en.getKey())) continue;
                    String id = en.getKey();
                    if (!ID.matcher(id).matches()) { p.add("events: id invalido '" + id + "' (a-z, 0-9, _)"); continue; }
                    if (!en.getValue().isJsonObject()) { p.add("events." + id + " debe ser un objeto"); continue; }
                    Event x = event(id, en.getValue().getAsJsonObject(), p);
                    if (x != null) events.put(id, x);
                }
            }
        }
        if (events.size() > MAX_EVENTS) p.add("demasiados eventos (" + MAX_EVENTS + " max)");
        if (!p.isEmpty()) throw new IllegalArgumentException(String.join("; ", p.subList(0, Math.min(6, p.size()))));
        return new AnnouncementsConfig(window, check, top, new Happy(happyOn, happyStyle), java.util.Collections.unmodifiableMap(events));
    }

    /** Keys of messages_es.json on disk during a reload: a message added in the same edit is not live yet when this file is checked. */
    private static final ThreadLocal<java.util.Set<String>> DISK_KEYS = ThreadLocal.withInitial(java.util.Set::of);

    private static Event event(String id, JsonObject j, List<String> p) {
        String where = "events." + id;
        boolean enabled = true;
        if (j.has("enabled")) { try { enabled = j.get("enabled").getAsBoolean(); } catch (RuntimeException e) { p.add(where + ".enabled debe ser true o false"); } }
        String kind = text(j, "kind", "text", where, p).toLowerCase(Locale.ROOT);
        if (!KINDS.contains(kind)) p.add(where + ".kind desconocido '" + kind + "' (" + String.join(", ", KINDS) + ")");
        DayOfWeek day = null;
        String dayRaw = text(j, "day", "", where, p);
        if (dayRaw.isEmpty()) p.add(where + ".day obligatorio (MON..SUN)");
        else day = parseDay(dayRaw);
        if (!dayRaw.isEmpty() && day == null) p.add(where + ".day invalido '" + dayRaw + "' (MON, TUE, WED, THU, FRI, SAT, SUN)");
        String time = text(j, "time", "", where, p);
        var tm = TIME.matcher(time);
        int hour = 0, minute = 0;
        if (!tm.matches()) p.add(where + ".time invalido '" + time + "' (formato HH:MM, hora de Chile)");
        else { hour = Integer.parseInt(tm.group(1)); minute = Integer.parseInt(tm.group(2)); }
        String audience = text(j, "audience", "broadcast", where, p).toLowerCase(Locale.ROOT);
        if (!AUDIENCES.contains(audience)) p.add(where + ".audience desconocida '" + audience + "' (" + String.join(", ", AUDIENCES) + ")");
        String key = text(j, "messageKey", "", where, p);
        if ("text".equals(kind) && key.isEmpty()) p.add(where + ".messageKey obligatorio para kind \"text\"");
        if (!key.isEmpty() && !MembershipMessages.has(key) && !MembershipMessages.bundled().containsKey(key) && !DISK_KEYS.get().contains(key)) p.add(where + ".messageKey '" + key + "' no existe en messages_es.json");
        if (("goal".equals(kind) || "tax".equals(kind) || "final".equals(kind)) && "staff".equals(audience)) { /* allowed: text is generic */ }
        String style = j.has("style") ? style(j.get("style"), where + ".style", p, "white") : "white";
        return new Event(id, enabled, kind, day == null ? DayOfWeek.MONDAY : day, hour, minute, audience, key, style);
    }

    static DayOfWeek parseDay(String s) {
        String t = s.trim().toUpperCase(Locale.ROOT);
        for (DayOfWeek d : DayOfWeek.values()) if (d.name().equals(t) || d.name().substring(0, 3).equals(t)) return d;
        return null;
    }

    private static String style(JsonElement e, String what, List<String> p, String def) {
        if (!e.isJsonPrimitive()) { p.add(what + " debe ser texto"); return def; }
        String s = e.getAsString().trim().toLowerCase(Locale.ROOT);
        if (COLOURS.contains(s) || HEX.matcher(s).matches()) return s;
        p.add(what + " invalido '" + s + "' (un color como gold, red, light_purple o #RRGGBB)");
        return def;
    }

    private static String text(JsonObject j, String k, String def, String where, List<String> p) {
        if (!j.has(k)) return def;
        if (!j.get(k).isJsonPrimitive()) { p.add(where + "." + k + " debe ser texto"); return def; }
        return j.get(k).getAsString();
    }

    private static int num(JsonObject o, String k, int def, int lo, int hi, List<String> p) {
        if (!o.has(k)) return def;
        try {
            double v = o.get(k).getAsDouble();
            if (v != Math.rint(v)) { p.add(k + " debe ser entero"); return def; }
            if (v < lo || v > hi) { p.add(k + "=" + (long) v + " fuera de rango (" + lo + ".." + hi + ")"); return def; }
            return (int) v;
        } catch (RuntimeException e) { p.add(k + " debe ser un numero"); return def; }
    }

    // ------------------------------------------------------------------------------------------------ reload

    /** ReloadParticipant for announcements.json. prepare() runs on the DB thread. */
    public static final class File implements ReloadParticipant {
        private final Consumer<AnnouncementsConfig> sink;
        public File(Consumer<AnnouncementsConfig> sink) { this.sink = sink; }

        @Override public String name() { return "announcements"; }

        @Override
        public Runnable prepare(Path dir) throws Exception {
            Path f = dir.resolve(FILE);
            Files.createDirectories(dir);
            if (!Files.exists(f)) ConfigManager.writeAtomic(f, ConfigManager.GSON.toJson(overlayTemplate()));
            String ref = ConfigManager.GSON.toJson(defaults().toJson());
            Path refFile = dir.resolve(DEFAULTS_FILE);
            if (!Files.exists(refFile) || !ref.equals(Files.readString(refFile, StandardCharsets.UTF_8))) ConfigManager.writeAtomic(refFile, ref);
            AnnouncementsConfig cfg;
            try {
                java.util.Set<String> disk = java.util.Set.of();
                try { disk = java.util.Set.copyOf(LayeredJson.readFile(dir.resolve(MembershipMessages.FILE)).keySet()); } catch (Exception ignored) { /* the messages file reports its own error */ }
                DISK_KEYS.set(disk);
                cfg = parse(LayeredJson.merge(defaults().toJson(), LayeredJson.readFile(f)));
            }
            catch (IllegalArgumentException e) { throw new IllegalStateException(e.getMessage()); }
            finally { DISK_KEYS.remove(); }
            long on = cfg.events().values().stream().filter(Event::enabled).count();
            ConfigManager.note("OK announcements: " + on + " avisos activos de " + cfg.events().size()
                    + " (un aviso cuya hora ya paso esta semana no se repite hasta la proxima)");
            return () -> sink.accept(cfg);
        }
    }
}
