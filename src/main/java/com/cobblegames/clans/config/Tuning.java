package com.cobblegames.clans.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C10: tuning.json, the ops/perf numbers of THIS node (periods, retention, lease lengths). Not game rules: those live in clan_settings.
 * Immutable. {@link #current()} is one volatile read; schedulers read it once per run (never per tick) and re-arm with the value
 * ({@link com.cobblegames.clans.util.Periodic}). Every default equals the literal the code used before, so a missing/empty file changes nothing.
 * A value out of its range, or a combination that breaks an invariant, rejects the whole file with a Spanish problem line.
 */
public final class Tuning {
    /** One knob: dotted path in the file (block.key), default, inclusive range, Spanish description. */
    public record Key(String path, long def, long min, long max, String desc) {
        public String block() { return path.substring(0, path.indexOf('.')); }
        public String name() { return path.substring(path.indexOf('.') + 1); }
    }

    private static final Map<String, Key> KEYS = new LinkedHashMap<>();

    private static Key k(String path, long def, long min, long max, String desc) {
        Key key = new Key(path, def, min, max, desc);
        KEYS.put(path, key);
        return key;
    }

    // ---- tier: LuckPerms pass for leader ranks
    public static final Key TIER_RESOLVE_EVERY = k("tier.resolveEverySeconds", 600, 30, 86400, "cada cuanto se revisan los rangos de los lideres (cada pasada consulta LuckPerms)");
    public static final Key TIER_RESOLVE_FIRST = k("tier.resolveFirstDelaySeconds", 45, 0, 3600, "espera de la primera pasada tras arrancar");
    // ---- bank: ledger recovery
    public static final Key BANK_RECOVERY_EVERY = k("bank.recoveryEverySeconds", 60, 10, 3600, "cada cuanto se concilian las operaciones de dinero pendientes");
    public static final Key BANK_RECOVERY_FIRST = k("bank.recoveryFirstSeconds", 20, 0, 3600, "espera de la primera conciliacion");
    // ---- missions: counter flush
    public static final Key MISSIONS_FLUSH = k("missions.flushSeconds", 5, 2, 60, "cada cuanto se guardan los contadores de misiones");
    public static final Key MISSIONS_COALESCE = k("missions.progressCoalesceSeconds", 30, 5, 600, "minimo entre dos avisos de progreso de un mismo clan");
    public static final Key MISSIONS_RELEASE = k("missions.releasePendingSeconds", 40, 10, 600, "tras cuanto tiempo se suelta un lote pendiente sin confirmar");
    public static final Key MISSIONS_DEDUP_BATCH = k("missions.maxBatchDedup", 5000, 100, 50000, "eventos de deduplicacion por lote");
    public static final Key MISSIONS_GIVE_UP = k("missions.giveUpAfter", 12, 3, 100, "intentos tras los que un lote se descarta (se pierden esos puntos: queda en el log)");
    // ---- missions: DawnDungeons clears -> MAZMORRAS (0.1.4)
    public static final Key DUNGEONS_POLL = k("dungeons.pollSeconds", 60, 0, 3600, "cada cuanto se leen las mazmorras completadas de DawnDungeons para la mision Mazmorras (0 = apagado)");
    public static final Key DUNGEONS_POLL_FIRST = k("dungeons.firstPollSeconds", 30, 0, 3600, "espera de la primera lectura (solo toma la base: lo anterior no cuenta)");
    // ---- clan base (0.1.7)
    public static final Key HOME_GUARD_SWEEP = k("home.guardBlacklistSeconds", 30, 10, 3600, "cada cuanto se relee la lista de dimensiones cerradas de RiskersEssentialsGuard para /clan base");
    // ---- retention
    public static final Key RETENTION_EVENTS_HOURS = k("retention.eventsHours", 24, 1, 720, "horas que se conserva el registro de eventos de sincronizacion");
    public static final Key RETENTION_AUDIT_DAYS = k("retention.auditDays", 365, 30, 3650, "dias que se conserva la auditoria");
    // ---- prizes
    public static final Key PRIZES_LEASE = k("prizes.leaseSeconds", 90, 30, 3600, "reserva de un premio mientras se envia (ha de sobrar para el envio)");
    public static final Key PRIZES_SWEEP_EVERY = k("prizes.sweepEverySeconds", 600, 60, 86400, "cada cuanto se limpian los permisos temporales de LuckPerms");
    public static final Key PRIZES_BOOT_SWEEP = k("prizes.bootSweepSeconds", 5, 0, 600, "limpieza inicial tras arrancar");
    // ---- week
    public static final Key WEEK_TICK = k("week.tickSeconds", 60, 10, 600, "cada cuanto se comprueba si toca cerrar la semana");
    public static final Key WEEK_FIRST_TICK = k("week.firstTickSeconds", 20, 0, 3600, "espera de la primera comprobacion");
    public static final Key WEEK_RETRY_AFTER_FAIL = k("week.retryAfterFailSeconds", 300, 30, 86400, "espera antes de reintentar un cierre fallido");
    public static final Key WEEK_LOOKBACK = k("week.lookbackWeeks", 8, 1, 52, "semanas hacia atras que se revisan por si quedo alguna sin cerrar");
    public static final Key WEEK_LEASE_TTL = k("week.leaseTtlSeconds", 120, 30, 3600, "reserva de cada paso del cierre entre nodos");
    // ---- claims / composer / membership
    public static final Key CLAIMS_SWEEP = k("claims.sweepSeconds", 60, 10, 3600, "cada cuanto se relee la lista de claims compartidos");
    public static final Key RANK_GATE_REFRESH = k("composer.rankRefreshSeconds", 60, 10, 3600, "cada cuanto se revisa si los jugadores conectados tienen rango de pago (tag junto al nombre)");
    public static final Key COMPOSER_SWEEP = k("composer.sweepSeconds", 30, 5, 3600, "cada cuanto se repasan los apodos de Carbon");
    public static final Key COMPOSER_BOOT_GRACE = k("composer.bootGraceSeconds", 300, 0, 86400, "con la BD caida al arrancar, cuanto tiempo se reserva el apodo para el compositor antes de que el escritor antiguo de Gyms tome el relevo (0 = no esperar)");
    public static final Key COMPOSER_HISTORY_DEPTH = k("composer.historyDepth", 3, 1, 10, "cuantos apodos propios recuerda el compositor por jugador (los que aun puede reemplazar o limpiar)");
    public static final Key COMPOSER_SCRUB_LOAD_TIMEOUT = k("composer.scrubLoadTimeoutSeconds", 20, 1, 600, "espera maxima por cada usuario de Carbon en /clanadmin composer limpiar");
    public static final Key COMPOSER_SCRUB_MAX_MINUTES = k("composer.scrubMaxMinutes", 30, 1, 1440, "tiempo total maximo de /clanadmin composer limpiar (lo que falte se informa como fallos y se repite)");
    public static final Key MEMBERSHIP_EVERY = k("membership.maintenanceEverySeconds", 600, 60, 86400, "cada cuanto corre el mantenimiento de membresia (lider inactivo, disoluciones, caducidades)");
    public static final Key MEMBERSHIP_FIRST = k("membership.maintenanceFirstSeconds", 120, 0, 3600, "espera de la primera pasada");

    public static final Tuning DEFAULTS = new Tuning(defaultValues());
    private static volatile Tuning current = DEFAULTS;

    private final Map<String, Long> values;

    private Tuning(Map<String, Long> values) { this.values = Collections.unmodifiableMap(values); }

    private static Map<String, Long> defaultValues() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (Key key : KEYS.values()) m.put(key.path(), key.def());
        return m;
    }

    /** The live tuning. One volatile read; call once per run, not per tick. */
    public static Tuning current() { return current; }

    /** Publishes {@code t} (the swap step of a reload). */
    public static void install(Tuning t) { current = t == null ? DEFAULTS : t; }

    public long get(Key key) { return values.getOrDefault(key.path(), key.def()); }
    public long ms(Key key) { return get(key) * 1000L; }
    public static Map<String, Key> keys() { return Collections.unmodifiableMap(KEYS); }

    /** Default file as JSON (blocks of numbers), also the reference written to tuning.defaults.json. */
    public static JsonObject defaultsJson() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        for (Key key : KEYS.values()) {
            JsonObject b = o.has(key.block()) ? o.getAsJsonObject(key.block()) : new JsonObject();
            b.addProperty(key.name(), key.def());
            o.add(key.block(), b);
        }
        return o;
    }

    /** Content of a NEW tuning.json: an overlay with nothing in it (the owner only writes what he changes). */
    public static JsonObject overlayTemplate() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Solo pon aqui lo que quieras cambiar (todos los valores y rangos estan en tuning.defaults.json). Ejemplo: {\"week\": {\"tickSeconds\": 30}}. Un valor fuera de rango rechaza la recarga. Es de ESTE nodo (cada nodo tiene su fichero).");
        return o;
    }

    /**
     * Parses the merged object (jar defaults + the owner's file). Throws IllegalArgumentException with the Spanish problem list when invalid;
     * unknown keys are returned through {@code warnings} (typos), not rejected.
     */
    public static Tuning parse(JsonObject merged, List<String> warnings) {
        List<String> problems = new ArrayList<>();
        Map<String, Long> m = defaultValues();
        for (var be : merged.entrySet()) {
            String block = be.getKey();
            if (LayeredJson.isMeta(block)) continue;
            if (!be.getValue().isJsonObject()) { problems.add(block + " debe ser un objeto de numeros"); continue; }
            for (var ke : be.getValue().getAsJsonObject().entrySet()) {
                String path = block + "." + ke.getKey();
                Key key = KEYS.get(path);
                if (key == null) { if (!LayeredJson.isMeta(ke.getKey())) warnings.add(path); continue; }
                Long v = asLong(ke.getValue());
                if (v == null) { problems.add(path + " debe ser un numero entero"); continue; }
                if (v < key.min() || v > key.max()) { problems.add(path + "=" + v + " fuera de rango (" + key.min() + ".." + key.max() + ")"); continue; }
                m.put(path, v);
            }
        }
        Tuning t = new Tuning(m);
        if (problems.isEmpty()) problems.addAll(t.invariants());
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems.subList(0, Math.min(6, problems.size()))));
        return t;
    }

    private static Long asLong(JsonElement e) {
        if (!e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (!p.isNumber()) return null;
        double d = p.getAsDouble();
        if (d != Math.rint(d)) return null;
        return p.getAsLong();
    }

    /** Combinations that would break a safety rule (checked after the ranges). */
    List<String> invariants() {
        List<String> p = new ArrayList<>();
        // a mission batch is released only after at least one more flush has had the chance to confirm it
        if (get(MISSIONS_RELEASE) <= get(MISSIONS_FLUSH)) p.add("missions.releasePendingSeconds debe ser mayor que missions.flushSeconds");
        // the recovery pass must not adopt ledger rows younger than the economy timeout (PendingOps.RECOVER_AGE_SECONDS stays in code), so it
        // is never faster than that wait: bank.recoveryEverySeconds >= 10 is enforced by the range
        return p;
    }
}
