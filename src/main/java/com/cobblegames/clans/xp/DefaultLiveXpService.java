package com.cobblegames.clans.xp;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.LiveRules;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.util.Periodic;
import com.cobblegames.clans.week.Eligibility;
import com.cobblegames.clans.week.WeekCalendar;
import com.cobblegames.clans.week.WeekJson;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * Idempotent "reconcile" of the live clan XP. One short transaction per clan: clan row lock FIRST (before any plain read, so the REPEATABLE READ snapshot
 * of a waiting node starts after the winner committed), then the week row (shared lock = seal fence), then the clan_week_clan row (created here only for
 * a clan that has missions for the OPEN week but no row yet, i.e. founded after the last S6). Owed = complete missions not yet in the ledger (value frozen) + qualified current members' PtC growth up to
 * rankMemberCap. The XP add, the ledger write, the XP_LIVE audit row (second ledger) and the BANK event are ONE transaction.
 */
public final class DefaultLiveXpService implements LiveXpService {
    private static final UUID NIL = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final WeekCalendar calendar;
    private final String nodeId;
    private final boolean runsWorkers;
    private final boolean allowsWrites;
    private final BooleanSupplier paused;

    // DB-thread state
    private Periodic tickTask;
    private long gateAtMs;
    private LiveXp.Gate gate = new LiveXp.Gate(false, false, "sin evaluar");
    private long lastSweepMs;
    private long lastFullMs;
    private boolean sweeping;
    private final Map<Long, Long> lastRunMs = new HashMap<>();
    private final Set<Long> deferred = new HashSet<>();
    private final Map<Long, String> lastFingerprint = new HashMap<>();
    private final Map<Long, Long> liveByClan = new HashMap<>();
    private long bootMs;
    private long spreadMs;
    private int tickWeek;
    private int liveTag = -1;
    private boolean refreshing;

    public DefaultLiveXpService(Database db, Daos daos, SettingsHolder settings, WeekCalendar calendar, String nodeId, boolean runsWorkers,
                                boolean allowsWrites, BooleanSupplier paused) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.calendar = calendar;
        this.nodeId = nodeId;
        this.runsWorkers = runsWorkers;
        this.allowsWrites = allowsWrites;
        this.paused = paused == null ? () -> false : paused;
    }

    @Override
    public void start() {
        // per-node stagger of the first sweep so two FULL nodes do not take the same locks at the same moment (base = xpLiveFirstSweepSec, hot)
        bootMs = System.currentTimeMillis();
        spreadMs = Math.floorMod(nodeId.hashCode(), 60) * 1000L;
        tickTask = db.executor().periodic(this::tick, 10_000L, () -> LiveXp.cfg(settings.get()).gateTickSec() * 1000L, 5_000L, 300_000L);
    }

    @Override
    public void stop() {
        Periodic t = tickTask;
        if (t != null) t.stop();
        tickTask = null;
    }

    // ------------------------------------------------------------------ gate

    /** Test hook: forget the cached gate. */
    public void invalidateGate() { db.executor().run(() -> gateAtMs = 0L); }

    /** The cached gate when it is fresh (no IO), else null. */
    private LiveXp.Gate gateCached(ClanSettings s) {
        long nowMs = System.currentTimeMillis();
        if (gateAtMs != 0L && nowMs - gateAtMs < LiveXp.cfg(s).gateCacheSec() * 1000L) return withFlag(gate, s);
        return null;
    }

    private LiveXp.Gate gate(Tx tx, ClanSettings s) throws SQLException {
        LiveXp.Gate cached = gateCached(s);
        if (cached != null) return cached;
        long nowMs = System.currentTimeMillis();
        List<NodeRow> nodes = daos.nodes().all(tx);
        gate = LiveXp.gate(LiveXp.cfg(s), nodes);
        gateAtMs = nowMs;
        LiveXpState.set(gate.effective(), gate.reason());
        return gate;
    }

    private static LiveXp.Gate withFlag(LiveXp.Gate g, ClanSettings s) {
        return new LiveXp.Gate(s.bool(LiveXp.ENABLED), g.open(), g.reason());
    }

    // ------------------------------------------------------------------ periodic tick (DB thread)

    private void tick() {
        try {
            checkGate();
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] xp en vivo tick: {}", e.toString());
        }
    }

    /**
     * Re-evaluates the gate from clan_nodes, publishes the node-local state (text variants), switches the flag off when the gate closed while the week
     * holds live credit (FULL nodes only), and starts a sweep when one is due. Runs every 30 s; public for tests.
     */
    public CompletableFuture<LiveXp.Gate> checkGate() {
        CompletableFuture<LiveXp.Gate> f = allowsWrites ? db.tx(this::gateTx) : db.read(this::gateTx);
        f.whenComplete((g, err) -> {
            if (err != null) {
                if (!Database.isUnavailable(err)) ClansMod.LOGGER.debug("[RiskersClans] xp en vivo: compuerta no evaluada: {}", err.toString());
                return;
            }
            db.executor().run(() -> afterGate(g));
        });
        return f;
    }

    private LiveXp.Gate gateTx(Tx tx) throws SQLException {
        LiveXp.Cfg cfg = LiveXp.cfg(settings.get());
        LiveXp.Gate g = LiveXp.gate(cfg, daos.nodes().all(tx));
        gate = g;
        gateAtMs = System.currentTimeMillis();
        tickWeek = calendar.weekIdOf(tx.now());
        if (allowsWrites && !g.open()) autoOffTx(tx, g);
        return g;
    }

    private void afterGate(LiveXp.Gate g) {
        LiveXp.Cfg cfg = LiveXp.cfg(settings.get());
        boolean was = LiveXpState.effective();
        LiveXpState.set(g.effective(), g.reason());
        if (cfg.enabled() && !g.open() && !was) ClansMod.LOGGER.warn("[RiskersClans] xp en vivo: interruptor ON pero compuerta cerrada ({})", g.reason());
        // every node (display nodes too) keeps its "credited this week" view fresh; a closed mode or a new week empties it
        if (!g.effective()) clearLive();
        else {
            if (liveTag != tickWeek) clearLive();
            refreshLive();
        }
        if (g.effective() && runsWorkers && allowsWrites && !paused.getAsBoolean()) {
            long now = System.currentTimeMillis();
            if (now >= bootMs + cfg.firstSweepSec() * 1000L + spreadMs && !sweeping && now - lastSweepMs >= cfg.sweepSec() * 1000L) {
                boolean full = now - lastFullMs >= cfg.fullPassSec() * 1000L;
                lastSweepMs = now;
                if (full) lastFullMs = now;
                sweep(full);
            }
        }
    }

    private void clearLive() {
        if (liveByClan.isEmpty() && liveTag == -1) return;
        liveByClan.clear();
        liveTag = -1;
        LiveXpState.setLiveByClan(liveByClan);
    }

    /** Cheap read (one query) of the week's ledgers, on every node: /clan nivel must not depend on this node having swept yet. */
    private void refreshLive() {
        if (refreshing || sweeping) return;
        refreshing = true;
        db.read(tx -> {
            int w = calendar.weekIdOf(tx.now());
            Map<Long, Long> live = new HashMap<>();
            for (ClanWeekRow r : daos.weeks().clanWeeks(tx, w)) {
                long t = LiveXp.parse(WeekJson.obj(r.resultJson())).effectiveT();
                if (t > 0) live.put(r.clanId(), t);
            }
            return Map.entry(w, live);
        }).whenComplete((e, err) -> db.executor().run(() -> {
            refreshing = false;
            if (err != null || e == null) return;
            if (liveTag != e.getKey()) { liveByClan.clear(); liveTag = e.getKey(); }
            // credit only grows inside a week: keep the larger of what a concurrent reconcile just wrote and what this read saw
            e.getValue().forEach((k, v) -> liveByClan.merge(k, v, Math::max));
            LiveXpState.setLiveByClan(liveByClan);
        }));
    }

    /** The gate is closed: if the flag is ON in the DB and the current week holds live credit (an old jar came back), switch the flag off and audit it. */
    private void autoOffTx(Tx tx, LiveXp.Gate g) throws SQLException {
        ClanSettings cur = new ClanSettings(settingsMap(tx));
        if (!cur.bool(LiveXp.ENABLED)) return;
        int w = calendar.weekIdOf(tx.now());
        long sum = 0;
        for (ClanWeekRow r : daos.weeks().clanWeeks(tx, w)) sum += LiveXp.parse(WeekJson.obj(r.resultJson())).effectiveT();
        if (sum <= 0) return;
        daos.settings().set(tx, LiveXp.ENABLED, "false");
        daos.audit().append(tx, new AuditEntry(0L, 0L, nodeId, NIL, ActorKind.SYSTEM, 0L, "XP_LIVE_AUTO_OFF",
                "{\"week\":" + w + ",\"live\":" + sum + ",\"reason\":\"" + g.reason().replace('"', '\'') + "\"}"));
        ClansMod.LOGGER.warn("[RiskersClans] XP_LIVE_AUTO_OFF: la compuerta se cerro con XP en vivo en la semana ({}); xpLiveEnabled puesto en false", g.reason());
    }

    private Map<String, String> settingsMap(Tx tx) throws SQLException {
        Map<String, String> m = new HashMap<>();
        for (var r : daos.settings().all(tx)) m.put(r.key(), r.value());
        return m;
    }

    // ------------------------------------------------------------------ triggers

    @Override
    public void onProgress(Collection<Pair> pairs) {
        if (!LiveXpState.effective() || pairs == null || pairs.isEmpty()) return;
        db.executor().run(() -> {
            long gapMs = LiveXp.cfg(settings.get()).minGapSec() * 1000L;
            long now = System.currentTimeMillis();
            for (Pair p : pairs) {
                long last = lastRunMs.getOrDefault(p.clanId(), 0L);
                if (now - last >= gapMs) {
                    lastRunMs.put(p.clanId(), now);
                    reconcile(p.clanId(), p.weekId());
                } else if (deferred.add(p.clanId())) {
                    db.executor().later(() -> {
                        deferred.remove(p.clanId());
                        lastRunMs.put(p.clanId(), System.currentTimeMillis());
                        reconcile(p.clanId(), p.weekId());
                    }, Math.max(100L, gapMs - (now - last)));
                }
            }
            if (lastRunMs.size() > 4096) lastRunMs.keySet().removeIf(k -> now - lastRunMs.get(k) > 3_600_000L);
        });
    }

    @Override
    public CompletableFuture<Outcome> reconcile(long clanId, int weekId) {
        return db.tx(tx -> reconcileTx(tx, clanId, weekId)).thenApply(o -> {
            if (o.credited()) db.executor().run(() -> {
                if (liveTag != weekId) { liveByClan.clear(); liveTag = weekId; }
                liveByClan.put(clanId, o.total());
                LiveXpState.setLiveByClan(liveByClan);
            });
            return o;
        }).exceptionally(e -> {
            if (!Database.isUnavailable(e)) ClansMod.LOGGER.warn("[RiskersClans] xp en vivo: clan {} semana {}: {}", clanId, weekId, e.toString());
            return Outcome.skip("error");
        });
    }

    /** The reconcile body. DB thread, inside the caller's transaction. */
    public Outcome reconcileTx(Tx tx, long clanId, int weekId) throws SQLException {
        ClanSettings s = settings.get();
        // A stale gate needs a plain SELECT (clan_nodes). On MariaDB (REPEATABLE READ) the first plain read pins the snapshot, so it must come AFTER the clan
        // lock: a node that waits for the other node's reconcile then reads the ledger that node committed, not the pre-wait one. A fresh cached gate does no IO.
        LiveXp.Gate cached = gateCached(s);
        if (cached != null && !cached.effective()) return Outcome.skip("compuerta cerrada");
        if (s.frozenAll() || paused.getAsBoolean()) return Outcome.skip("congelado");
        long now = tx.now();
        if (weekId != calendar.weekIdOf(now)) return Outcome.skip("semana no vigente");
        Optional<ClanRow> lc = daos.clans().lockById(tx, clanId);                       // FIRST lock, before any plain read
        if (lc.isEmpty()) return Outcome.skip("sin clan");
        if (cached == null && !gate(tx, s).effective()) return Outcome.skip("compuerta cerrada");
        ClanRow clan = lc.get();
        if (clan.state() != ClanState.ACTIVE) return Outcome.skip("clan no activo");
        if (clan.xpAppliedWeek() >= weekId) return Outcome.skip("semana ya pagada");
        Optional<WeekRow> wk = daos.weeks().weekFenced(tx, weekId);                      // seal fence
        if (wk.isEmpty() || !"OPEN".equals(wk.get().status())) return Outcome.skip("semana no abierta");
        List<MissionRow> missionRows = daos.weeks().missions(tx, clanId, weekId);
        Optional<ClanWeekRow> cw = daos.weeks().clanWeek(tx, weekId, clanId);
        if (cw.isEmpty()) {
            // a clan founded after the last S6 has missions for the week but no clan_week_clan row until the Monday close: create it (same defaults as the
            // tax / disband writers; snapshot N 0 = "no row" for the tax engine). Clans without missions for the week are not touched.
            if (missionRows.isEmpty()) return Outcome.skip("sin fila de semana");
            daos.weeks().upsertClanWeek(tx, new ClanWeekRow(weekId, clanId, com.cobblegames.clans.week.RankingMath.effectiveDivision(clan.level(), 0), 0, 0L, 0.0, 0, 0L, "{}"));
            cw = daos.weeks().clanWeek(tx, weekId, clanId);
            if (cw.isEmpty()) return Outcome.skip("sin fila de semana");
        }
        LiveXp.Ledger live = LiveXp.parse(WeekJson.obj(cw.get().resultJson()));
        if (live.revoked()) return Outcome.skip("revocado");

        List<String> complete = new ArrayList<>();
        for (MissionRow m : missionRows) {
            if (m.target() > 0 && m.progress() >= m.target()) complete.add(m.type().name());
        }
        Map<UUID, MemberRow> members = new HashMap<>();
        for (MemberRow m : daos.members().byClan(tx, clanId)) members.put(m.uuid(), m);
        long start = calendar.startOf(weekId);
        long end = calendar.endOf(weekId);
        long cap = LiveRules.get().rankMemberCap();
        Map<String, Long> want = new LinkedHashMap<>();
        for (MemberWeekRow r : daos.weeks().members(tx, clanId, weekId)) {
            MemberRow m = members.get(r.uuid());
            if (m == null || r.points() <= 0) continue;                                   // only CURRENT members earn live
            PlayerRow pr = daos.players().byUuid(tx, r.uuid()).orElse(null);
            long playtime = Math.max(pr == null ? 0L : pr.playtimeS(), m.playtimeS());
            boolean online = pr == null ? m.onlineMode() : pr.onlineMode();
            Eligibility.Inputs in = new Eligibility.Inputs(playtime, Math.max(0L, Math.min(now, end) - m.joinedAt()), m.joinedAt() <= start,
                    WeekJson.byType(r.pointsByTypeJson()), online);
            if (Eligibility.qualified(in, s)) want.put(r.uuid().toString(), Math.min(r.points(), cap));
        }
        LiveXp.Delta d = LiveXp.delta(live, complete, want, com.cobblegames.clans.week.WeekTuning.num(s, com.cobblegames.clans.week.WeekTuning.XP_PER_MISSION, 150));
        if (d.isEmpty()) return new Outcome("sin cambios", 0L, live.t());
        LiveXp.Ledger next = LiveXp.merge(live, d);
        daos.clans().addXp(tx, clanId, d.total());
        if (!daos.weeks().setLiveXp(tx, weekId, clanId, next.toJson())) throw new SQLException("liveXp: fila de semana desaparecida " + clanId);
        JsonObject detail = new JsonObject();
        detail.addProperty("week", weekId);
        detail.addProperty("delta", d.total());
        detail.addProperty("t", next.t());
        detail.add("m", mapJson(d.missions()));
        detail.add("p", mapJson(d.members()));
        daos.audit().append(tx, new AuditEntry(0L, 0L, tx.node(), NIL, ActorKind.SYSTEM, clanId, LiveXp.AUDIT_ACTION, detail.toString()));
        daos.clans().touch(tx, clanId, EventKind.BANK);
        return new Outcome("OK", d.total(), next.t());
    }

    private static JsonObject mapJson(Map<String, Long> m) {
        JsonObject o = new JsonObject();
        m.forEach(o::addProperty);
        return o;
    }

    // ------------------------------------------------------------------ sweep

    private static final Set<String> SETTLED = Set.of("OK", "sin cambios", "revocado");

    private record Snapshot(int week, Map<Long, String> fingerprints, Set<Long> active, Map<Long, Long> live) {}

    @Override
    public CompletableFuture<Integer> sweep(boolean full) {
        CompletableFuture<Integer> out = new CompletableFuture<>();
        db.executor().run(() -> {
            if (sweeping) { out.complete(0); return; }
            sweeping = true;
            db.read(this::snapshot).whenComplete((snap, err) -> db.executor().run(() -> {
                if (err != null) { sweeping = false; out.complete(0); return; }
                if (snap == null) { clearLive(); sweeping = false; out.complete(0); return; }   // week not OPEN yet: nothing of "this week" to show
                if (liveTag != snap.week()) lastFingerprint.clear();
                liveByClan.clear();
                liveByClan.putAll(snap.live());
                liveTag = snap.week();
                LiveXpState.setLiveByClan(liveByClan);
                List<Long> targets = new ArrayList<>();
                for (Long id : snap.active()) {
                    String fp = snap.fingerprints().get(id);
                    if (full || !fp.equals(lastFingerprint.get(id))) targets.add(id);
                }
                targets.sort(Long::compare);
                runBatches(targets, 0, snap, 0, out);
            }));
        });
        return out;
    }

    private Snapshot snapshot(Tx tx) throws SQLException {
        int w = calendar.weekIdOf(tx.now());
        Optional<WeekRow> wk = daos.weeks().week(tx, w);
        if (wk.isEmpty() || !"OPEN".equals(wk.get().status())) return null;
        Map<Long, long[]> mf = daos.weeks().missionFingerprints(tx, w);
        Map<Long, long[]> bf = daos.weeks().memberFingerprints(tx, w);
        Map<Long, String> fps = new HashMap<>();
        Set<Long> active = new HashSet<>();
        Map<Long, Long> live = new HashMap<>();
        for (ClanWeekRow r : daos.weeks().clanWeeks(tx, w)) {
            long id = r.clanId();
            long[] a = mf.getOrDefault(id, new long[2]);
            long[] b = bf.getOrDefault(id, new long[3]);
            fps.put(id, a[0] + ":" + a[1] + ":" + b[0] + ":" + b[1] + ":" + b[2]);
            if (a[0] > 0 || b[2] > 0) active.add(id);
            long t = LiveXp.parse(WeekJson.obj(r.resultJson())).effectiveT();
            if (t > 0) live.put(id, t);
        }
        // clans with progress rows but no clan_week_clan row yet (founded after the last S6): reconcile creates the row
        Set<Long> extra = new HashSet<>(mf.keySet());
        extra.addAll(bf.keySet());
        for (Long id : extra) {
            if (fps.containsKey(id)) continue;
            long[] a = mf.getOrDefault(id, new long[2]);
            long[] b = bf.getOrDefault(id, new long[3]);
            fps.put(id, a[0] + ":" + a[1] + ":" + b[0] + ":" + b[1] + ":" + b[2]);
            if (a[0] > 0 || b[2] > 0) active.add(id);
        }
        return new Snapshot(w, fps, active, live);
    }

    /** Batches of xpLiveBatchSize clans, one transaction each, queued behind whatever else the DB thread has (so interactive work interleaves). */
    private void runBatches(List<Long> ids, int from, Snapshot snap, int credited, CompletableFuture<Integer> out) {
        if (from >= ids.size()) {
            sweeping = false;
            out.complete(credited);
            return;
        }
        LiveXp.Cfg cfg = LiveXp.cfg(settings.get());
        int to = Math.min(ids.size(), from + cfg.batchSize());
        CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
        for (int i = from; i < to; i++) {
            long id = ids.get(i);
            chain = chain.thenCompose(n -> reconcile(id, snap.week()).thenApply(o -> {
                // only a settled outcome parks the clan until its counters change; a transient skip (gate, frozen, no row, not active, week not open...) retries
                if (SETTLED.contains(o.status())) lastFingerprint.put(id, snap.fingerprints().get(id));
                return n + (o.credited() ? 1 : 0);
            }));
        }
        chain.whenComplete((n, e) -> db.executor().later(() -> runBatches(ids, to, snap, credited + (n == null ? 0 : n), out), cfg.batchPauseMs()));
    }

    // ------------------------------------------------------------------ admin

    @Override
    public CompletableFuture<List<String>> estado() {
        return db.read(tx -> {
            ClanSettings s = new ClanSettings(settingsMap(tx));
            LiveXp.Cfg cfg = LiveXp.cfg(s);
            List<NodeRow> nodes = daos.nodes().all(tx);
            LiveXp.Gate g = LiveXp.gate(cfg, nodes);
            int w = calendar.weekIdOf(tx.now());
            long sum = 0;
            int clans = 0, revoked = 0, mismatch = 0;
            for (ClanWeekRow r : daos.weeks().clanWeeks(tx, w)) {
                LiveXp.Ledger l = LiveXp.parse(WeekJson.obj(r.resultJson()));
                if (l.revoked()) revoked++;
                long t = l.effectiveT();
                long a = LiveXpLedger.auditMax(daos, tx, r.clanId(), w);
                if (!l.revoked() && a != t) mismatch++;
                if (t > 0) { clans++; sum += t; }
            }
            List<String> out = new ArrayList<>();
            String state = !cfg.enabled() ? "OFF (sin credito en vivo)" : g.open() ? "ON-abierto (acreditando)" : "ON-retenido: compuerta cerrada (" + g.reason() + ")";
            out.add("XP en vivo, semana " + w + ": " + state);
            out.add("Credito de la semana: " + sum + " XP en " + clans + " clan(es)" + (revoked > 0 ? ", " + revoked + " revocado(s)" : "")
                    + (mismatch > 0 ? ", AVISO: " + mismatch + " clan(es) con los dos registros distintos (usa verificar)" : ""));
            if (!cfg.enabled() && sum > 0) {
                out.add("Esta semana tiene XP en vivo (L=" + sum + "): no arranques un jar 0.1.5 hasta el cierre del lunes o ejecuta revertir.");
            }
            for (String n : cfg.fullNodes()) {
                String v = nodes.stream().filter(x -> x.node().equals(n)).map(x -> x.version() + " (esquema " + x.schemaVersion() + ")").findFirst().orElse("SIN REGISTRO");
                out.add("  nodo FULL " + n + ": " + v);
            }
            out.add("Minimo " + cfg.minVersion() + " | barrido " + cfg.sweepSec() + " s | pasada completa " + cfg.fullPassSec() + " s | separacion " + cfg.minGapSec() + " s");
            return out;
        });
    }

    /**
     * Revert / correct must not run while a close is between its seal (S1) and its prize step (S3): S3 would pay from a ledger this command is about to
     * change. Refuses when the target week or ANY week is SEALED. Plain reads (no week lock: the clan lock order of reconcile is clan, then week).
     */
    private String closingBlock(Tx tx, int weekId) throws SQLException {
        Optional<WeekRow> wk = daos.weeks().week(tx, weekId);
        if (wk.isPresent() && "SEALED".equals(wk.get().status())) return "la semana " + weekId + " esta sellada (cierre en curso); espera a que termine.";
        try (java.sql.PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_weeks WHERE status=?")) {
            ps.setString(1, "SEALED");
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0) return "hay un cierre semanal en curso (semana sellada); espera a que termine.";
            }
        }
        return null;
    }

    private long levelFloor(ClanSettings s, int level) { return level <= 1 ? 0L : s.levelXp(level); }

    @Override
    public CompletableFuture<List<String>> revertir(int weekId, long onlyClan, boolean confirm) {
        return db.tx(tx -> {
            List<String> out = new ArrayList<>();
            ClanSettings s = new ClanSettings(settingsMap(tx));
            if (s.bool(LiveXp.ENABLED)) { out.add("Rechazado: xpLiveEnabled debe estar en false antes de revertir."); return out; }
            String closing = closingBlock(tx, weekId);
            if (closing != null) { out.add("Rechazado: " + closing); return out; }
            out.add((confirm ? "REVERTIR" : "SIMULACRO de revertir") + " semana " + weekId + (onlyClan > 0 ? " clan " + onlyClan : ""));
            for (ClanWeekRow r : daos.weeks().clanWeeks(tx, weekId)) {
                if (onlyClan > 0 && r.clanId() != onlyClan) continue;
                Optional<ClanRow> lc = daos.clans().lockById(tx, r.clanId());
                if (lc.isEmpty()) continue;
                ClanRow c = lc.get();
                LiveXp.Ledger l = LiveXp.parse(WeekJson.obj(r.resultJson()));
                long L = l.effectiveT();
                if (L <= 0) continue;
                if (c.xpAppliedWeek() >= weekId) { out.add("  clan " + r.clanId() + ": la semana ya cerro (usa corregir); omitido"); continue; }
                long floor = levelFloor(s, c.level());
                long target = Math.max(floor, c.xp() - L);
                target = Math.min(target, c.xp());
                long shortfall = Math.max(0L, floor - (c.xp() - L));
                out.add("  clan " + r.clanId() + " " + c.name() + ": xp " + c.xp() + " -> " + target + " (credito " + L + ")"
                        + (shortfall > 0 ? " AVISO nivel " + c.level() + " conservado, faltan " + shortfall + " XP de descuento" : ""));
                if (!confirm) continue;
                daos.clans().addXp(tx, r.clanId(), target - c.xp());
                JsonObject led = l.toJson();
                led.addProperty("revoked", true);
                daos.weeks().setLiveXp(tx, weekId, r.clanId(), led);
                daos.audit().append(tx, new AuditEntry(0L, 0L, tx.node(), NIL, ActorKind.SYSTEM, r.clanId(), "XP_LIVE_REVERT",
                        "{\"week\":" + weekId + ",\"before\":" + c.xp() + ",\"after\":" + target + ",\"live\":" + L + ",\"shortfall\":" + shortfall + "}"));
                daos.clans().touch(tx, r.clanId(), EventKind.BANK);
            }
            return out;
        });
    }

    /** Clans whose close was a 0.1.5 style one: a ledger exists but the week_prize audit row carries no "live" field. */
    private List<long[]> flagged(Tx tx, int weekId, List<String> out) throws SQLException {
        List<long[]> res = new ArrayList<>();
        for (ClanWeekRow r : daos.weeks().clanWeeks(tx, weekId)) {
            JsonObject rj = WeekJson.obj(r.resultJson());
            LiveXp.Ledger l = LiveXp.parse(rj);
            long jsonT = l.effectiveT();
            long auditT = LiveXpLedger.auditMax(daos, tx, r.clanId(), weekId);
            if (!l.revoked() && jsonT != auditT) out.add("  clan " + r.clanId() + ": registros distintos (json " + jsonT + ", auditoria " + auditT + ")");
            long L = l.revoked() ? 0L : Math.max(jsonT, auditT);
            if (L <= 0) continue;
            JsonObject prize = null;
            for (AuditEntry e : daos.audit().byClanAction(tx, r.clanId(), "week_prize", 6)) {
                JsonObject o = WeekJson.obj(e.detailJson());
                if (WeekJson.getInt(o, "week", 0) == weekId) { prize = o; break; }
            }
            if (prize == null) continue;                                             // not closed yet
            if (!prize.has("live")) {
                boolean done = WeekJson.getBool(rj, "liveCorrected", false);
                out.add("  clan " + r.clanId() + ": cierre estilo 0.1.5 con credito en vivo " + L + (done ? " (ya corregido)" : " -> DOBLE CONTEO"));
                if (!done) res.add(new long[] {r.clanId(), L});
            }
        }
        return res;
    }

    @Override
    public CompletableFuture<List<String>> verificar(int weekId) {
        return db.read(tx -> {
            List<String> out = new ArrayList<>();
            out.add("Verificar XP en vivo, semana " + weekId);
            List<long[]> bad = flagged(tx, weekId, out);
            out.add(bad.isEmpty() ? "OK: ningun clan con doble conteo" : "ATENCION: " + bad.size() + " clan(es) con doble conteo (usa corregir " + weekId + ")");
            return out;
        });
    }

    @Override
    public CompletableFuture<List<String>> corregir(int weekId, boolean confirm) {
        return db.tx(tx -> {
            List<String> out = new ArrayList<>();
            out.add((confirm ? "CORREGIR" : "SIMULACRO de corregir") + " semana " + weekId);
            ClanSettings s = new ClanSettings(settingsMap(tx));
            String closing = closingBlock(tx, weekId);
            if (closing != null) { out.add("Rechazado: " + closing); return out; }
            for (long[] f : flagged(tx, weekId, out)) {
                Optional<ClanRow> lc = daos.clans().lockById(tx, f[0]);
                if (lc.isEmpty()) continue;
                ClanRow c = lc.get();
                long floor = levelFloor(s, c.level());
                long target = Math.min(c.xp(), Math.max(floor, c.xp() - f[1]));
                out.add("  clan " + f[0] + " " + c.name() + ": xp " + c.xp() + " -> " + target);
                if (!confirm) continue;
                daos.clans().addXp(tx, f[0], target - c.xp());
                JsonObject patch = new JsonObject();
                patch.addProperty("liveCorrected", true);
                daos.weeks().mergeResultJson(tx, weekId, f[0], patch);
                daos.audit().append(tx, new AuditEntry(0L, 0L, tx.node(), NIL, ActorKind.SYSTEM, f[0], "XP_LIVE_CORRECT",
                        "{\"week\":" + weekId + ",\"before\":" + c.xp() + ",\"after\":" + target + ",\"live\":" + f[1] + "}"));
                daos.clans().touch(tx, f[0], EventKind.BANK);
            }
            return out;
        });
    }
}
