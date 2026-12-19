package com.cobblegames.clans.config;

import com.cobblegames.clans.ClansMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns config/RiskersClans/. current() is a lock-free read of an immutable-by-convention object (safe from any thread, including
 * pb4 placeholder callbacks). Disk IO happens in loadInitial() (boot, before the server accepts players: the single documented
 * exception) and in reload(), which the caller MUST run on the DB executor.
 *
 * <p>reload() (F1): every file is checked and reported, one line per file ({@code OK nombre ...} / {@code ERROR nombre: motivo}); if ANY
 * check fails nothing is swapped. The swaps then run together, each in its own try/catch, and the new {@link HotState} is published through
 * one AtomicReference.
 */
public final class ConfigManager {
    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Everything a reload publishes together. Immutable. */
    public record HotState(ClansConfig config, Tuning tuning, long generation) {}

    /**
     * config.json keys that need a restart, with the reason. A prefix ending in '.' covers a whole object. Changes are reported as
     * {@code IGNORADO} and the old value is kept.
     */
    static final String[][] RESTART_ONLY = {
            {"nodeMode", "decide que modulos existen"},
            {"nodeId", "identifica el nodo en la base de datos"},
            {"db.", "necesita un DataSource nuevo"},
            {"timezone", "define los ids de semana"},
            {"economy.enabled", "dinero real: decision del dueno"},
            {"economy.currency", "mezclaria monedas con operaciones pendientes"},
            {"missions.enabled", "cableado de modulos"},
            {"redis.", "el suscriptor se crea al arrancar"},
    };

    /** Sub-objects of a restart-only object that ARE live (the rest of the object keeps its boot value). */
    static final java.util.Set<String> LIVE_SUBKEYS = java.util.Set.of("db.pool");

    private final Path dir;
    private final AtomicReference<HotState> state = new AtomicReference<>();
    private final List<ReloadParticipant> participants = new CopyOnWriteArrayList<>();
    private final AtomicBoolean forcedReadOnly = new AtomicBoolean();
    /** Notes participants add during prepare() (warnings that do not reject the reload). Reload runs on one thread. */
    private static final ThreadLocal<List<String>> NOTES = new ThreadLocal<>();

    public ConfigManager(Path dir) { this.dir = dir; participants.add(new TuningFile()); }

    /** Participants call this inside prepare() to attach a warning to the report (no effect outside a reload). */
    public static void note(String line) {
        List<String> n = NOTES.get();
        if (n != null) n.add(line);
    }

    /** DB schema newer than this jar (T21): every writer gate reads readOnly(), so keep it on across reloads. */
    public void forceReadOnly() {
        forcedReadOnly.set(true);
        HotState s = state.get();
        if (s != null && !s.config().readOnly) {
            ClansConfig copy = GSON.fromJson(GSON.toJson(s.config()), ClansConfig.class); // never mutate the published object
            copy.readOnly = true;
            state.set(new HotState(copy, s.tuning(), s.generation()));
        }
    }

    public boolean readOnly() {
        HotState s = state.get();
        return forcedReadOnly.get() || (s != null && s.config().readOnly);
    }

    public Path dir() { return dir; }
    public ClansConfig current() { HotState s = state.get(); return s == null ? null : s.config(); }
    public HotState hot() { return state.get(); }
    public void register(ReloadParticipant p) { participants.add(p); }

    private volatile String ownReloadToken = "";
    /** Token of the "recargar todos" this node issued (it reloaded at once): its own heartbeat must not reload a second time. */
    public String ownReloadToken() { return ownReloadToken; }
    public void noteOwnReloadToken(String t) { ownReloadToken = t == null ? "" : t; }

    private final List<Runnable> afterApply = new CopyOnWriteArrayList<>();

    /** C9: runs on the DB thread after a SUCCESSFUL reload published its state (apply pool numbers, resend the command tree...). Each in its own try/catch. */
    public void afterApply(Runnable r) { afterApply.add(r); }

    private final List<java.util.function.Supplier<List<String>>> afterApplyLines = new CopyOnWriteArrayList<>();

    /** Like afterApply, but the returned lines (OK/AVISO/ERROR ...) are appended to the reload report. DB thread, after the new state is published. */
    public void afterApplyLines(java.util.function.Supplier<List<String>> s) { afterApplyLines.add(s); }

    /** Boot only (before players): an invalid tuning.json warns and the defaults rule; the node must still start. */
    private Tuning loadTuningAtBoot() {
        try { Tuning t = TuningFile.read(dir, new ArrayList<>()); Tuning.install(t); return t; }
        catch (Exception e) {
            ClansMod.LOGGER.warn("[RiskersClans] tuning.json no valido, uso los valores por defecto: {}", e.getMessage());
            Tuning.install(Tuning.DEFAULTS);
            return Tuning.DEFAULTS;
        }
    }

    /** Boot, DB thread (NodeRuntime.boot): reads/creates tuning.json and publishes it. Modules read Tuning.current() only in init/start, later in boot. */
    public void loadTuningOnDbThread() {
        Tuning t = loadTuningAtBoot();
        HotState s = state.get();
        if (s != null) state.set(new HotState(s.config(), t, s.generation()));
    }

    /** Boot only. Writes a default config.json when missing. Throws on an invalid file: the node then stays DISABLED. */
    public ClansConfig loadInitial() throws IOException {
        Files.createDirectories(dir);
        Path f = dir.resolve("config.json");
        if (!Files.exists(f)) writeAtomic(f, GSON.toJson(new ClansConfig()));
        ClansConfig c = parse(f);
        List<String> problems = c.validate();
        if (!problems.isEmpty()) throw new IOException("config.json invalido: " + String.join("; ", problems));
        if (forcedReadOnly.get()) c.readOnly = true;
        Tuning.install(Tuning.DEFAULTS);   // the real tuning.json is read on the DB thread (loadTuningOnDbThread), never on the main thread
        state.set(new HotState(c, Tuning.DEFAULTS, 1L));
        return c;
    }

    /**
     * Hot reload (/clanadmin recargar). Call on the DB executor. Returns one Spanish line per file: {@code OK ...}, {@code AVISO ...},
     * {@code IGNORADO ...} or {@code ERROR ...}. Nothing is applied when any line starts with ERROR.
     */
    public List<String> reload() {
        List<String> report = new ArrayList<>();
        HotState oldState = state.get();
        ClansConfig old = oldState == null ? null : oldState.config();
        boolean failed = false;

        ClansConfig fresh = null;
        try {
            fresh = parse(dir.resolve("config.json"));
            List<String> problems = fresh.validate();
            if (!problems.isEmpty()) {
                failed = true;
                report.add("ERROR config.json: " + String.join("; ", problems));
                fresh = null;
            } else {
                report.add("OK config.json");
                try {
                    List<String> unknown = LayeredJson.unknownKeys(GSON.toJsonTree(new ClansConfig()).getAsJsonObject(), LayeredJson.readFile(dir.resolve("config.json")));
                    if (!unknown.isEmpty()) report.add("AVISO config.json: claves que este jar no conoce (error de escritura?): " + String.join(", ", unknown.subList(0, Math.min(8, unknown.size()))));
                } catch (IOException ignored) { /* parse() above already accepted the file */ }
            }
        } catch (Exception e) {
            failed = true;
            report.add("ERROR config.json: no se pudo leer (" + e.getMessage() + ")");
        }

        List<NamedSwap> swaps = new ArrayList<>();
        NOTES.set(new ArrayList<>());
        try {
            for (ReloadParticipant p : participants) {
                int before = NOTES.get().size();
                try {
                    Runnable swap = p.prepare(dir);
                    swaps.add(new NamedSwap(p.name(), swap));
                    List<String> mine = NOTES.get().subList(before, NOTES.get().size());
                    if (mine.isEmpty()) report.add("OK " + p.name());
                    else for (String n : mine) report.add((n.startsWith("AVISO") || n.startsWith("OK ") ? "" : "OK " + p.name() + ": ") + n);
                } catch (Exception e) {
                    failed = true;
                    report.add("ERROR " + p.name() + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        } finally {
            NOTES.remove();
        }
        if (fresh != null && old != null) report.addAll(keepRestartOnly(old, fresh)); else if (fresh != null) { /* no previous state */ }
        if (failed) {
            report.add("ERROR la recarga se rechazo: se mantienen los valores anteriores");
            return report;
        }
        for (NamedSwap s : swaps) {
            try { s.swap.run(); }
            catch (RuntimeException e) {
                report.add("ERROR " + s.name + ": el cambio fallo (" + e + ")");
                ClansMod.LOGGER.warn("[RiskersClans] swap {} fallo: {}", s.name, e.toString());
            }
        }
        if (forcedReadOnly.get()) fresh.readOnly = true;
        state.set(new HotState(fresh, Tuning.current(), oldState == null ? 1L : oldState.generation() + 1));
        for (Runnable r : afterApply) {
            try { r.run(); }
            catch (RuntimeException e) {
                report.add("ERROR despues de aplicar: " + e);
                ClansMod.LOGGER.warn("[RiskersClans] hook posterior a la recarga fallo: {}", e.toString());
            }
        }
        for (java.util.function.Supplier<List<String>> s : afterApplyLines) {
            try { report.addAll(s.get()); }
            catch (RuntimeException e) {
                report.add("ERROR despues de aplicar: " + e);
                ClansMod.LOGGER.warn("[RiskersClans] hook con informe fallo: {}", e.toString());
            }
        }
        com.cobblegames.clans.util.Periodic.rearmAllIfShorter();   // a shorter period applies now, not after the old delay
        return report;
    }

    private record NamedSwap(String name, Runnable swap) {}

    /** True when the report has an ERROR line (the reload was rejected or part of it failed). */
    public static boolean hasErrors(List<String> report) {
        return report.stream().anyMatch(l -> l.startsWith("ERROR"));
    }

    /** Copies restart-only values from old into fresh (in place); returns IGNORADO lines for the ones that differed. */
    static List<String> keepRestartOnly(ClansConfig old, ClansConfig fresh) {
        List<String> ignored = new ArrayList<>();
        if (old == null) return ignored;
        JsonObject o = GSON.toJsonTree(old).getAsJsonObject();
        JsonObject n = GSON.toJsonTree(fresh).getAsJsonObject();
        for (String[] rule : RESTART_ONLY) {
            String key = rule[0];
            if (key.endsWith(".")) {
                String obj = key.substring(0, key.length() - 1);
                JsonElement a = o.get(obj), b = n.get(obj);
                if (a != null && b != null && a.isJsonObject() && b.isJsonObject()) {
                    for (var e : b.getAsJsonObject().entrySet()) {
                        JsonElement oa = a.getAsJsonObject().get(e.getKey());
                        if (LIVE_SUBKEYS.contains(obj + "." + e.getKey())) continue;   // db.pool is applied live
                        if (oa != null && !oa.equals(e.getValue())) ignored.add("IGNORADO " + obj + "." + e.getKey() + " (requiere reinicio: " + rule[1] + ")");
                    }
                    JsonObject keep = a.deepCopy().getAsJsonObject();
                    for (String live : LIVE_SUBKEYS) if (live.startsWith(obj + ".") && b.getAsJsonObject().has(live.substring(obj.length() + 1))) keep.add(live.substring(obj.length() + 1), b.getAsJsonObject().get(live.substring(obj.length() + 1)));
                    n.add(obj, keep);
                }
            } else if (key.contains(".")) {
                String[] p = key.split("\\.");
                JsonElement a = o.get(p[0]), b = n.get(p[0]);
                if (a != null && b != null && a.isJsonObject() && b.isJsonObject()) {
                    JsonElement oa = a.getAsJsonObject().get(p[1]);
                    JsonElement nb = b.getAsJsonObject().get(p[1]);
                    if (oa != null && !oa.equals(nb)) ignored.add("IGNORADO " + key + " (requiere reinicio: " + rule[1] + ")");
                    if (oa != null) b.getAsJsonObject().add(p[1], oa);
                }
            } else {
                JsonElement oa = o.get(key), nb = n.get(key);
                if (oa != null && !oa.equals(nb)) ignored.add("IGNORADO " + key + " (requiere reinicio: " + rule[1] + ")");
                if (oa != null) n.add(key, oa);
            }
        }
        ClansConfig kept = GSON.fromJson(n, ClansConfig.class);
        copyInto(kept, fresh);
        return ignored;
    }

    private static void copyInto(ClansConfig from, ClansConfig to) {
        to.nodeMode = from.nodeMode;
        to.nodeId = from.nodeId;
        to.timezone = from.timezone;
        to.economy = from.economy;
        to.missions = from.missions;
        to.db = from.db;
        to.sync = from.sync;
        to.courier = from.courier;
        to.redis = from.redis;
    }

    public static ClansConfig parseString(String json) { return GSON.fromJson(json, ClansConfig.class); }

    private static ClansConfig parse(Path f) throws IOException {
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            ClansConfig c = GSON.fromJson(r, ClansConfig.class);
            if (c == null) throw new IOException("fichero vacio");
            return c;
        } catch (com.google.gson.JsonParseException e) {
            throw new IOException("JSON invalido: " + e.getMessage(), e);
        }
    }

    /** Reads a side file (badwords.json, ...). Participants call this inside prepare(). */
    public <T> T readJson(String file, Type type) throws IOException {
        try (Reader r = Files.newBufferedReader(dir.resolve(file), StandardCharsets.UTF_8)) {
            return GSON.fromJson(r, type);
        }
    }

    /** Creates a side file with default content when absent (boot or reload, off the server thread). */
    public void writeDefaultIfMissing(String file, Object defaults) throws IOException {
        Path f = dir.resolve(file);
        if (!Files.exists(f)) writeAtomic(f, GSON.toJson(defaults));
    }

    public static void writeAtomic(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) { w.write(content); }
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        ClansMod.LOGGER.debug("[RiskersClans] wrote {}", target);
    }
}
