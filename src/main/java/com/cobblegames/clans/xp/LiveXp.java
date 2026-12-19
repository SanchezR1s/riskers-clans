package com.cobblegames.clans.xp;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.NodeRow;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure helpers of the real-time clan XP (0.1.6): the per-clan-week ledger kept in {@code clan_week_clan.result_json.liveXp}, the settings view, the
 * dotted version compare and the FULL-node version gate. No IO, no state.
 */
public final class LiveXp {
    private LiveXp() {}

    public static final String ENABLED = "xpLiveEnabled";
    public static final String FULL_NODES = "xpLiveFullNodes";
    public static final String SWEEP_SEC = "xpLiveSweepSec";
    public static final String FULL_PASS_SEC = "xpLiveFullPassSec";
    public static final String MIN_GAP_SEC = "xpLiveMinGapSec";
    public static final String MIN_VERSION = "xpLiveMinVersion";
    public static final String LIDERES_HOOK_LIVE = "lideresHookLive";
    public static final String GATE_TICK_SEC = "xpLiveGateTickSec";
    public static final String GATE_CACHE_SEC = "xpLiveGateCacheSec";
    public static final String BATCH_SIZE = "xpLiveBatchSize";
    public static final String BATCH_PAUSE_MS = "xpLiveBatchPauseMs";
    public static final String FIRST_SWEEP_SEC = "xpLiveFirstSweepSec";
    public static final String AUDIT_ACTION = "XP_LIVE";

    /** What has been credited live for one clan-week. m = mission type -> xp (value frozen at credit time), p = member uuid -> xp, t = total. */
    public record Ledger(long t, Map<String, Long> m, Map<String, Long> p, boolean revoked) {
        public static final Ledger EMPTY = new Ledger(0L, Map.of(), Map.of(), false);

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("t", t);
            JsonObject mo = new JsonObject();
            m.forEach(mo::addProperty);
            JsonObject po = new JsonObject();
            p.forEach(po::addProperty);
            o.add("m", mo);
            o.add("p", po);
            if (revoked) o.addProperty("revoked", true);
            return o;
        }

        /** The credited total as far as the ledger is concerned (0 when revoked). */
        public long effectiveT() { return revoked ? 0L : t; }
    }

    /** Reads result_json.liveXp; absent or malformed reads as the empty ledger. */
    public static Ledger parse(JsonObject resultJson) {
        if (resultJson == null || !resultJson.has("liveXp") || !resultJson.get("liveXp").isJsonObject()) return Ledger.EMPTY;
        JsonObject o = resultJson.getAsJsonObject("liveXp");
        long t = longOf(o.get("t"));
        boolean revoked = o.has("revoked") && o.get("revoked").isJsonPrimitive() && o.get("revoked").getAsBoolean();
        return new Ledger(t, longMap(o.get("m")), longMap(o.get("p")), revoked);
    }

    private static Map<String, Long> longMap(JsonElement e) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (e != null && e.isJsonObject()) {
            for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) out.put(x.getKey(), longOf(x.getValue()));
        }
        return out;
    }

    private static long longOf(JsonElement e) {
        try { return e == null ? 0L : e.getAsLong(); } catch (RuntimeException ex) { return 0L; }
    }

    /** Result of one reconcile computation. */
    public record Delta(Map<String, Long> missions, Map<String, Long> members, long total) {
        public boolean isEmpty() { return total <= 0L; }
    }

    /**
     * What is owed now and not yet credited. {@code completeMissionTypes} = types of the complete missions; {@code memberWant} = uuid -> min(points, cap)
     * for current qualified members. Credits only ever grow (never negative).
     */
    public static Delta delta(Ledger live, List<String> completeMissionTypes, Map<String, Long> memberWant, long xpPerMission) {
        Map<String, Long> m = new LinkedHashMap<>();
        long total = 0L;
        if (xpPerMission > 0) {
            for (String type : completeMissionTypes) {
                if (live.m().containsKey(type) || m.containsKey(type)) continue;
                m.put(type, xpPerMission);
                total += xpPerMission;
            }
        }
        Map<String, Long> p = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : memberWant.entrySet()) {
            long have = live.p().getOrDefault(e.getKey(), 0L);
            if (e.getValue() > have) {
                p.put(e.getKey(), e.getValue() - have);
                total += e.getValue() - have;
            }
        }
        return new Delta(m, p, total);
    }

    /** New ledger = old + delta. */
    public static Ledger merge(Ledger live, Delta d) {
        Map<String, Long> m = new LinkedHashMap<>(live.m());
        d.missions().forEach(m::put);
        Map<String, Long> p = new LinkedHashMap<>(live.p());
        d.members().forEach((k, v) -> p.merge(k, v, Long::sum));
        return new Ledger(live.t() + d.total(), m, p, live.revoked());
    }

    // ------------------------------------------------------------------ version gate

    /** Numeric dotted version ("0.1.6", "0.1.10-dev" -> {0,1,10}); null when unparseable. */
    public static long[] parseVersion(String v) {
        if (v == null) return null;
        String s = v.trim();
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isDigit(c) || c == '.')) { cut = i; break; }
        }
        String num = s.substring(0, cut);
        if (num.isEmpty() || num.startsWith(".") || num.endsWith(".") || num.contains("..")) return null;
        String[] parts = num.split("\\.");
        long[] out = new long[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) out[i] = Long.parseLong(parts[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    /** True when {@code version} is at least {@code min}. A suffix ("-dev") counts as lower than the plain release of equal numbers; unparseable = false. */
    public static boolean atLeast(String version, String min) {
        long[] a = parseVersion(version);
        long[] b = parseVersion(min);
        if (a == null || b == null) return false;
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            long x = i < a.length ? a[i] : 0L, y = i < b.length ? b[i] : 0L;
            if (x != y) return x > y;
        }
        boolean suffixed = version.trim().length() > numericLength(version.trim());
        return !suffixed || min.trim().length() > numericLength(min.trim());
    }

    private static int numericLength(String s) {
        int i = 0;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
        return i;
    }

    /** Typed view of the new settings. */
    public record Cfg(boolean enabled, List<String> fullNodes, int sweepSec, int fullPassSec, int minGapSec, String minVersion, boolean lideresHookLive,
                      int gateTickSec, int gateCacheSec, int batchSize, int batchPauseMs, int firstSweepSec) {}

    public static Cfg cfg(ClanSettings s) {
        List<String> nodes = new ArrayList<>();
        for (String n : s.str(FULL_NODES).split(",")) if (!n.isBlank()) nodes.add(n.trim());
        return new Cfg(s.bool(ENABLED), List.copyOf(nodes), clamp(s.num(SWEEP_SEC), 30, 3600, 300), clamp(s.num(FULL_PASS_SEC), 300, 7200, 1800),
                clamp(s.num(MIN_GAP_SEC), 0, 600, 10), s.str(MIN_VERSION).isBlank() ? "0.1.6" : s.str(MIN_VERSION).trim(), s.bool(LIDERES_HOOK_LIVE),
                clamp(s.num(GATE_TICK_SEC), 5, 300, 30), clamp(s.num(GATE_CACHE_SEC), 5, 600, 60), clamp(s.num(BATCH_SIZE), 1, 100, 10),
                numOr(s, BATCH_PAUSE_MS, 0, 5000, 100), numOr(s, FIRST_SWEEP_SEC, 0, 600, 20));
    }

    private static int clamp(long v, int lo, int hi, int def) {
        if (v == 0L && lo > 0) return def;
        return (int) Math.max(lo, Math.min(hi, v));
    }

    /** For settings where 0 is legal: only a blank / unparseable value reads as {@code def}. */
    private static int numOr(ClanSettings s, String key, int lo, int hi, int def) {
        String raw = s.str(key).trim();
        if (raw.isEmpty()) return def;
        try { return (int) Math.max(lo, Math.min(hi, Long.parseLong(raw))); } catch (NumberFormatException e) { return def; }
    }

    /** Gate verdict: open = live credit may be written; reason names the blocking node (empty when open). */
    public record Gate(boolean enabled, boolean open, String reason) {
        public boolean effective() { return enabled && open; }
    }

    /**
     * Gate: every node listed in xpLiveFullNodes must have a clan_nodes row whose version is >= xpLiveMinVersion. Heartbeat age is irrelevant (a stale
     * row on an old version blocks), a missing row blocks, an unparseable version blocks. Nodes not listed (display nodes) never matter.
     */
    public static Gate gate(Cfg c, List<NodeRow> nodes) {
        if (c.fullNodes().isEmpty()) return new Gate(c.enabled(), false, "xpLiveFullNodes vacio");
        for (String name : c.fullNodes()) {
            NodeRow row = null;
            for (NodeRow n : nodes) if (n.node().equals(name)) { row = n; break; }
            if (row == null) return new Gate(c.enabled(), false, name + ": sin registro (nunca arranco con 0.1.6)");
            if (!atLeast(row.version(), c.minVersion())) return new Gate(c.enabled(), false, name + ": version " + row.version() + " < " + c.minVersion());
        }
        return new Gate(c.enabled(), true, "");
    }
}
