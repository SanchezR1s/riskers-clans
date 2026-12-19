package com.cobblegames.clans.command;

import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.LayeredJson;
import com.cobblegames.clans.config.ReloadParticipant;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * menus.json (C8): the data behind {@link ClanMenus}. Which Ceremony menu opens for a player, how it is opened and which menu ids exist are all
 * file content, hot-reloadable with /clanadmin recargar. Immutable; {@link ClanMenus} reads the current instance through one volatile reference
 * (pure O(1), no IO). Pure: no Minecraft classes.
 *
 * <p>Rules are evaluated top to bottom, the first whose {@code if} block matches wins. Closed predicates (all given ones must hold):
 * {@code inClan} (bool), {@code nodeWrites} (bool), {@code state} (name or list of ACTIVE/GRACE/FROZEN/...), {@code role} (LEADER/OFFICER/MEMBER or list),
 * {@code minLevel} (int, level &gt;= N), {@code division} (name or list). A rule without {@code if} always matches. {@code menu} is a key of
 * {@code menus}/{@code extra} or a literal menu id.
 */
public record MenusConfig(boolean enabled, String ceremonyModId, String openCommand, String scriptPrefix,
                          Map<String, String> menus, Map<String, String> extra, List<Rule> rules, String fallback, Render render) {

    /** Pre-render shape (tests / callers that do not care about the conf renderer): default render block. */
    public MenusConfig(boolean enabled, String ceremonyModId, String openCommand, String scriptPrefix,
                       Map<String, String> menus, Map<String, String> extra, List<Rule> rules, String fallback) {
        this(enabled, ceremonyModId, openCommand, scriptPrefix, menus, extra, rules, fallback, Render.defaults());
    }

    /**
     * The "render" block of menus.json: the mod writes the {@code clan_*.conf} files itself from the jar templates + lang/menus_text_es.json
     * (see menus.MenuConfRenderer). {@code ids} empty = every menu. {@code reload}: "watcher" = write scripts/{reloadScript}.js (Ceremony's file
     * watcher runs a new or changed script once. NOT free: Ceremony runs that script ON THE SERVER THREAD and loadDirectory reads and parses every conf in
     * the clans-only reloadDir (13 clan confs) once per re-render; the renderer only triggers it when a conf really changed or staff ask for it), "command" = run {@code reloadCommand} as the console
     * (server thread, one command dispatch), "none" = only write the confs (staff run the one-shot by hand).
     * {@code reloadDir}: a folder that holds ONLY the clan_*.conf files (a mirror the renderer keeps in step with {@code targetDir} when reload is not "none").
     * The re-register script loads THIS folder, so the one-off main-thread read covers the 13 clan menus and never ArcPhone's or any other mod's confs.
     * Must differ from {@code targetDir} and not contain or sit inside it.
     */
    public record Render(boolean enabled, String targetDir, List<String> ids, String reload, String reloadScript, String reloadCommand, String reloadDir) {
        public static final String DEFAULT_RELOAD_DIR = "config/RiskersClans/ceremony_guis";
        public static Render defaults() { return new Render(true, "config/ceremony/guis", List.of(), "watcher", "_clans_autoreload", "", DEFAULT_RELOAD_DIR); }
        public boolean wants(String id) { return ids.isEmpty() || ids.contains(id); }
    }

    /** One selection rule. Null predicate = not tested. */
    public record Rule(Boolean inClan, Boolean nodeWrites, Set<String> states, Set<String> roles, Integer minLevel, Set<String> divisions, String menu) {
        boolean matches(Ctx c) {
            if (inClan != null && inClan != c.inClan()) return false;
            if (nodeWrites != null && nodeWrites != c.nodeWrites()) return false;
            if (states != null && !states.contains(c.state())) return false;
            if (roles != null && !roles.contains(c.role())) return false;
            if (minLevel != null && c.level() < minLevel) return false;
            return divisions == null || divisions.contains(c.division());
        }
    }

    /** What the rules look at; strings are upper-case enum names ("" when not in a clan). */
    public record Ctx(boolean inClan, boolean nodeWrites, String state, String role, int level, String division) {}

    public static final String FILE = "menus.json";
    static final Pattern MENU_ID = Pattern.compile("[a-z0-9_]{1,48}");
    static final Pattern PREFIX = Pattern.compile("[a-z0-9_]{0,32}");
    static final Pattern MOD_ID = Pattern.compile("[a-z0-9_\\-]{1,64}");
    static final Set<String> PREDICATES = Set.of("inClan", "nodeWrites", "state", "role", "minLevel", "division");
    static final Set<String> STATES = Set.of("ACTIVE", "GRACE", "FROZEN", "DISBANDED");
    static final Set<String> ROLES = Set.of("LEADER", "OFFICER", "MEMBER");
    static final String DEFAULT_TEMPLATE = "execute as {player} run ceremony js {script}";

    public static MenusConfig defaults() {
        Map<String, String> menus = new LinkedHashMap<>();
        menus.put("noClan", "clan_sin_clan");
        menus.put("leader", "clan_menu_lider");
        menus.put("member", "clan_menu_miembro");
        menus.put("frozen", "clan_menu_congelado");
        menus.put("display", "clan_menu_display");
        List<Rule> rules = List.of(
                new Rule(false, null, null, null, null, null, "clan_sin_clan"),
                new Rule(null, false, null, null, null, null, "clan_menu_display"),
                new Rule(null, null, Set.of("FROZEN"), null, null, null, "clan_menu_congelado"),
                new Rule(null, null, null, Set.of("LEADER"), null, null, "clan_menu_lider"),
                new Rule(null, null, null, null, null, null, "clan_menu_miembro"));
        return new MenusConfig(true, "ceremony", DEFAULT_TEMPLATE, "clan_open_", Map.copyOf(menus), Map.of(), rules, "help", Render.defaults());
    }

    /** The default file as JSON (written when menus.json is missing). */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Primera regla que coincide gana. Predicados: inClan, nodeWrites, state, role, minLevel, division. menu = clave de menus/extra o id directo.");
        o.addProperty("enabled", enabled);
        o.addProperty("ceremonyModId", ceremonyModId);
        o.addProperty("openCommand", openCommand);
        o.addProperty("scriptPrefix", scriptPrefix);
        JsonObject m = new JsonObject();
        menus.forEach(m::addProperty);
        o.add("menus", m);
        JsonObject x = new JsonObject();
        extra.forEach(x::addProperty);
        o.add("extra", x);
        JsonArray rs = new JsonArray();
        for (Rule r : rules) {
            JsonObject ro = new JsonObject();
            JsonObject cond = new JsonObject();
            if (r.inClan() != null) cond.addProperty("inClan", r.inClan());
            if (r.nodeWrites() != null) cond.addProperty("nodeWrites", r.nodeWrites());
            if (r.states() != null) cond.add("state", arr(r.states()));
            if (r.roles() != null) cond.add("role", arr(r.roles()));
            if (r.minLevel() != null) cond.addProperty("minLevel", r.minLevel());
            if (r.divisions() != null) cond.add("division", arr(r.divisions()));
            if (cond.size() > 0) ro.add("if", cond);
            ro.addProperty("menu", r.menu());
            rs.add(ro);
        }
        o.add("rules", rs);
        o.addProperty("fallback", fallback);
        JsonObject rn = new JsonObject();
        rn.addProperty("enabled", render.enabled());
        rn.addProperty("targetDir", render.targetDir());
        JsonArray ids = new JsonArray();
        render.ids().forEach(ids::add);
        rn.add("ids", ids);
        rn.addProperty("reload", render.reload());
        rn.addProperty("reloadScript", render.reloadScript());
        rn.addProperty("reloadCommand", render.reloadCommand());
        rn.addProperty("reloadDir", render.reloadDir());
        o.add("render", rn);
        return o;
    }

    private static JsonArray arr(Set<String> s) {
        JsonArray a = new JsonArray();
        new TreeSet<>(s).forEach(a::add);
        return a;
    }

    /** Parses and validates; throws IllegalArgumentException with the Spanish problem list when invalid. */
    public static MenusConfig parse(JsonObject o) {
        List<String> problems = new ArrayList<>();
        MenusConfig d = defaults();
        boolean enabled = bool(o, "enabled", d.enabled(), problems);
        String mod = str(o, "ceremonyModId", d.ceremonyModId(), problems);
        if (!MOD_ID.matcher(mod).matches()) problems.add("ceremonyModId invalido");
        String template = str(o, "openCommand", d.openCommand(), problems);
        problems.addAll(checkTemplate(template));
        String prefix = str(o, "scriptPrefix", d.scriptPrefix(), problems);
        if (!PREFIX.matcher(prefix).matches()) problems.add("scriptPrefix invalido (a-z, 0-9, _)");
        Map<String, String> menus = strMap(o, "menus", d.menus(), problems);
        Map<String, String> extra = strMap(o, "extra", d.extra(), problems);
        String fallback = str(o, "fallback", d.fallback(), problems);
        if (!fallback.equals("help") && !MENU_ID.matcher(fallback).matches() && !menus.containsKey(fallback) && !extra.containsKey(fallback)) problems.add("fallback debe ser help o un menu");
        List<Rule> rules = new ArrayList<>();
        if (!o.has("rules")) rules.addAll(d.rules());
        else if (!o.get("rules").isJsonArray()) problems.add("rules debe ser una lista");
        else {
            int i = 0;
            for (JsonElement re : o.getAsJsonArray("rules")) {
                i++;
                if (!re.isJsonObject()) { problems.add("rules[" + i + "] debe ser un objeto"); continue; }
                Rule r = rule(re.getAsJsonObject(), i, menus, extra, problems);
                if (r != null) rules.add(r);
            }
            if (rules.size() > 64) problems.add("demasiadas reglas (64 max)");
        }
        Render render = parseRender(o, d.render(), problems);
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems.subList(0, Math.min(6, problems.size()))));
        return new MenusConfig(enabled, mod, template, prefix, Map.copyOf(menus), Map.copyOf(extra), List.copyOf(rules), fallback, render);
    }

    static final Pattern SCRIPT_NAME = Pattern.compile("[A-Za-z0-9_]{1,48}");
    static final Set<String> RELOAD_MODES = Set.of("watcher", "command", "none");
    static final Set<String> RENDER_KEYS = Set.of("enabled", "targetDir", "ids", "reload", "reloadScript", "reloadCommand", "reloadDir");

    private static Render parseRender(JsonObject o, Render def, List<String> problems) {
        if (!o.has("render")) return def;
        if (!o.get("render").isJsonObject()) { problems.add("render debe ser un objeto"); return def; }
        JsonObject r = o.getAsJsonObject("render");
        for (String k : r.keySet()) if (!LayeredJson.isMeta(k) && !RENDER_KEYS.contains(k)) problems.add("render: clave desconocida '" + k + "'");
        boolean en = bool(r, "enabled", def.enabled(), problems);
        String dir = str(r, "targetDir", def.targetDir(), problems);
        String reload = str(r, "reload", def.reload(), problems);
        String script = str(r, "reloadScript", def.reloadScript(), problems);
        String cmd = str(r, "reloadCommand", def.reloadCommand(), problems);
        String rdir = str(r, "reloadDir", def.reloadDir(), problems).replace('\\', '/');
        List<String> ids = new ArrayList<>();
        if (r.has("ids")) {
            if (!r.get("ids").isJsonArray()) problems.add("render.ids debe ser una lista");
            else for (JsonElement e : r.getAsJsonArray("ids")) {
                String v = e.isJsonPrimitive() ? e.getAsString() : "";
                if (!MENU_ID.matcher(v).matches()) problems.add("render.ids: id invalido '" + v + "'");
                else ids.add(v);
            }
        }
        dir = dir.replace('\\', '/');
        if (dir.isBlank() || dir.startsWith("/") || dir.contains("..") || dir.matches("^[A-Za-z]:.*") || dir.indexOf('\0') >= 0)
            problems.add("render.targetDir debe ser una ruta relativa al servidor, sin '..'");
        else if (!dir.matches("[A-Za-z0-9_./-]+")) problems.add("render.targetDir solo admite letras, numeros, _ . / -");
        if (rdir.isBlank() || rdir.startsWith("/") || rdir.contains("..") || rdir.matches("^[A-Za-z]:.*") || rdir.indexOf('\0') >= 0)
            problems.add("render.reloadDir debe ser una ruta relativa al servidor, sin '..'");
        else if (!rdir.matches("[A-Za-z0-9_./-]+")) problems.add("render.reloadDir solo admite letras, numeros, _ . / -");
        else {
            String a = trimSlashes(java.nio.file.Paths.get(rdir).normalize().toString().replace('\\', '/')), b = trimSlashes(java.nio.file.Paths.get(dir).normalize().toString().replace('\\', '/'));
            if (a.equals(b) || b.startsWith(a + "/") || a.startsWith(b + "/"))
                problems.add("render.reloadDir debe ser una carpeta SOLO de menus de clanes, distinta de targetDir y sin contenerla ni estar dentro");
        }
        if (!RELOAD_MODES.contains(reload)) problems.add("render.reload debe ser watcher, command o none");
        if (!SCRIPT_NAME.matcher(script).matches()) problems.add("render.reloadScript invalido (letras, numeros, _)");
        if ("command".equals(reload)) {
            if (cmd.isBlank()) problems.add("render.reloadCommand esta vacio y reload=command");
            if (cmd.indexOf(';') >= 0 || cmd.indexOf('\n') >= 0 || cmd.indexOf('\r') >= 0 || cmd.indexOf('{') >= 0 || cmd.indexOf('}') >= 0)
                problems.add("render.reloadCommand no puede contener ; { } ni saltos de linea");
        }
        return new Render(en, dir, List.copyOf(ids), reload, script, cmd, rdir);
    }

    private static String trimSlashes(String p) {
        String x = p.replaceAll("/+", "/");
        if (x.startsWith("./")) x = x.substring(2);
        while (x.endsWith("/")) x = x.substring(0, x.length() - 1);
        return x;
    }

    /** openCommand must contain {player} and {script} exactly once each and no ';' or line break. */
    static List<String> checkTemplate(String t) {
        List<String> p = new ArrayList<>();
        if (count(t, "{player}") != 1) p.add("openCommand necesita {player} exactamente una vez");
        if (count(t, "{script}") != 1) p.add("openCommand necesita {script} exactamente una vez");
        String rest = t.replace("{player}", "").replace("{script}", "");
        if (rest.indexOf('{') >= 0 || rest.indexOf('}') >= 0) p.add("openCommand solo admite {player} y {script}");
        if (t.indexOf(';') >= 0 || t.indexOf('\n') >= 0 || t.indexOf('\r') >= 0) p.add("openCommand no puede contener ; ni saltos de linea");
        return p;
    }

    private static int count(String s, String sub) {
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) { n++; i += sub.length(); }
        return n;
    }

    private static Rule rule(JsonObject ro, int idx, Map<String, String> menus, Map<String, String> extra, List<String> problems) {
        String menu = ro.has("menu") && ro.get("menu").isJsonPrimitive() ? ro.get("menu").getAsString() : null;
        if (menu == null) { problems.add("rules[" + idx + "] sin menu"); return null; }
        String id = menus.getOrDefault(menu, extra.getOrDefault(menu, menu));
        if (!MENU_ID.matcher(id).matches()) { problems.add("rules[" + idx + "]: id de menu invalido '" + id + "'"); return null; }
        Boolean inClan = null, nodeWrites = null;
        Set<String> states = null, roles = null, divisions = null;
        Integer minLevel = null;
        if (ro.has("if")) {
            if (!ro.get("if").isJsonObject()) { problems.add("rules[" + idx + "].if debe ser un objeto"); return null; }
            JsonObject c = ro.getAsJsonObject("if");
            for (String k : c.keySet()) if (!PREDICATES.contains(k)) problems.add("rules[" + idx + "]: predicado desconocido '" + k + "'");
            try {
                if (c.has("inClan")) inClan = c.get("inClan").getAsBoolean();
                if (c.has("nodeWrites")) nodeWrites = c.get("nodeWrites").getAsBoolean();
                if (c.has("minLevel")) minLevel = c.get("minLevel").getAsInt();
                if (c.has("state")) states = nameSet(c.get("state"), STATES, "state", idx, problems);
                if (c.has("role")) roles = nameSet(c.get("role"), ROLES, "role", idx, problems);
                if (c.has("division")) divisions = nameSet(c.get("division"), null, "division", idx, problems);
            } catch (RuntimeException e) {
                problems.add("rules[" + idx + "].if con un valor de tipo incorrecto");
                return null;
            }
        }
        return new Rule(inClan, nodeWrites, states, roles, minLevel, divisions, id);
    }

    private static Set<String> nameSet(JsonElement e, Set<String> allowed, String what, int idx, List<String> problems) {
        Set<String> out = new TreeSet<>();
        if (e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) out.add(x.getAsString().toUpperCase(Locale.ROOT));
        else out.add(e.getAsString().toUpperCase(Locale.ROOT));
        if (allowed != null) for (String s : out) if (!allowed.contains(s)) problems.add("rules[" + idx + "]: " + what + " desconocido '" + s + "'");
        return out;
    }

    private static boolean bool(JsonObject o, String k, boolean def, List<String> p) {
        if (!o.has(k)) return def;
        try { return o.get(k).getAsBoolean(); } catch (RuntimeException e) { p.add(k + " debe ser true o false"); return def; }
    }

    private static String str(JsonObject o, String k, String def, List<String> p) {
        if (!o.has(k)) return def;
        if (!o.get(k).isJsonPrimitive()) { p.add(k + " debe ser texto"); return def; }
        return o.get(k).getAsString();
    }

    private static Map<String, String> strMap(JsonObject o, String k, Map<String, String> def, List<String> p) {
        if (!o.has(k)) return def;
        if (!o.get(k).isJsonObject()) { p.add(k + " debe ser un objeto"); return def; }
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : o.getAsJsonObject(k).entrySet()) {
            if (!e.getValue().isJsonPrimitive()) { p.add(k + "." + e.getKey() + " debe ser texto"); continue; }
            String v = e.getValue().getAsString();
            if (!MENU_ID.matcher(v).matches()) p.add(k + "." + e.getKey() + ": id de menu invalido '" + v + "'");
            out.put(e.getKey(), v);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ use

    /** Menu id chosen for {@code ctx}, or {@code null} when nothing should open (fallback "help"). Pure O(rules). */
    public String choose(Ctx ctx) {
        for (Rule r : rules) if (r.matches(ctx)) return r.menu();
        String fb = menus.getOrDefault(fallback, extra.getOrDefault(fallback, fallback));
        return "help".equals(fb) ? null : fb;
    }

    /** Resolves a /clan menu &lt;clave&gt; key through {@code extra}, then {@code menus}; null when unknown. */
    public String resolveKey(String key) {
        String id = extra.get(key);
        return id != null ? id : menus.get(key);
    }

    /** Resolves a /clan menu &lt;clave&gt; key through {@code extra} ONLY: keys of {@code menus} are chosen by the rules, never by hand. */
    public String resolveExtra(String key) { return extra.get(key); }

    public String scriptFor(String menuId) { return scriptPrefix + menuId; }

    /** The console command that opens {@code menuId} for {@code playerName}; null when the name is not a safe token. */
    public String command(String playerName, String menuId) {
        if (!safeName(playerName) || !MENU_ID.matcher(menuId).matches()) return null;
        return openCommand.replace("{player}", playerName).replace("{script}", scriptFor(menuId));
    }

    static boolean safeName(String s) { return s != null && s.matches("[A-Za-z0-9_.\\-]{1,32}"); }

    /** Every menu id the file can open (for the Ceremony file check). */
    public Set<String> allMenuIds() {
        Set<String> out = new TreeSet<>();
        out.addAll(menus.values());
        out.addAll(extra.values());
        for (Rule r : rules) out.add(r.menu());
        return Collections.unmodifiableSet(out);
    }

    // ------------------------------------------------------------------------------------------------ reload

    public static final String DEFAULTS_FILE = "menus.defaults.json";

    /** Content of a NEW menus.json: an OVERLAY on the jar defaults (only what the owner changes), so a newer jar's new menus and rules still arrive. */
    public static JsonObject overlayTemplate() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Solo pon aqui lo que quieras cambiar (el modelo completo esta en menus.defaults.json). Los objetos se fusionan clave a clave: \"menus\": {\"leader\": \"mi_menu\"} cambia solo esa entrada. \"rules\" y las listas se reemplazan enteras. Primera regla que coincide gana. Predicados: inClan, nodeWrites, state, role, minLevel, division.");
        return o;
    }

    /**
     * Menu ids whose .conf and opener script exist under {@code root} (the server directory). A conf the renderer will write ({@code render.enabled}
     * and a jar template for the id) counts as present. {@code notes} receives one AVISO line per menu that lacks a file.
     */
    public static Set<String> verify(Path root, MenusConfig cfg, List<String> notes) {
        Set<String> verified = new TreeSet<>();
        for (String id : cfg.allMenuIds()) {
            boolean gui = Files.exists(root.resolve(cfg.render().targetDir()).resolve(id + ".conf"))
                    || (cfg.render().enabled() && cfg.render().wants(id) && com.cobblegames.clans.menus.MenuTemplates.has(id));
            boolean script = Files.exists(root.resolve("scripts").resolve(cfg.scriptFor(id) + ".js"));
            if (gui && script) verified.add(id);
            else notes.add("AVISO menus: falta " + (gui ? "" : cfg.render().targetDir() + "/" + id + ".conf ") + (script ? "" : "scripts/" + cfg.scriptFor(id) + ".js")
                    + " (ese menu abrira /clan ayuda hasta que subas el fichero y hagas /clanadmin recargar)");
        }
        return verified;
    }

    /** ReloadParticipant for menus.json. prepare() runs on the DB thread: file IO is fine here. */
    public static final class File implements ReloadParticipant {
        private final java.util.function.Consumer<MenusConfig> sink;
        private final java.util.function.Consumer<Set<String>> verifiedSink;
        public File(java.util.function.Consumer<MenusConfig> sink) { this(sink, v -> { }); }
        /** {@code verifiedSink} receives the menu ids whose .conf and opener script exist (null = not checked), so a missing file falls back to /clan ayuda. */
        public File(java.util.function.Consumer<MenusConfig> sink, java.util.function.Consumer<Set<String>> verifiedSink) { this.sink = sink; this.verifiedSink = verifiedSink; }

        @Override public String name() { return "menus"; }

        @Override
        public Runnable prepare(Path dir) throws Exception {
            Path f = dir.resolve(FILE);
            Files.createDirectories(dir);
            if (!Files.exists(f)) ConfigManager.writeAtomic(f, ConfigManager.GSON.toJson(overlayTemplate()));
            String ref = ConfigManager.GSON.toJson(defaults().toJson());
            Path refFile = dir.resolve(DEFAULTS_FILE);
            if (!Files.exists(refFile) || !ref.equals(Files.readString(refFile, java.nio.charset.StandardCharsets.UTF_8))) ConfigManager.writeAtomic(refFile, ref);
            JsonObject disk = LayeredJson.readFile(f);
            MenusConfig cfg;
            try { cfg = parse(LayeredJson.merge(defaults().toJson(), disk)); }
            catch (IllegalArgumentException e) { throw new IllegalStateException(e.getMessage()); }
            Path root = dir.getParent() == null ? null : dir.getParent().getParent();
            int missing = 0;
            Set<String> verified = null;
            if (root != null && cfg.enabled()) {
                List<String> notes = new ArrayList<>();
                verified = verify(root, cfg, notes);
                missing = notes.size();
                notes.forEach(ConfigManager::note);
            }
            ConfigManager.note("OK menus: " + cfg.allMenuIds().size() + " menus, " + cfg.rules().size() + " reglas" + (missing > 0 ? ", " + missing + " sin ficheros de Ceremony" : ""));
            final MenusConfig next = cfg;
            final Set<String> ok = verified == null ? null : Collections.unmodifiableSet(verified);
            return () -> { sink.accept(next); verifiedSink.accept(ok); };
        }
    }
}
