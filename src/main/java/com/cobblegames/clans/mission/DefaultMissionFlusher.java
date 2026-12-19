package com.cobblegames.clans.mission;

import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.week.MissionGenerator;
import com.cobblegames.clans.week.WeekCalendar;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * DB thread, every 5 s: drains the counters, applies authoritative caps/dedup in SQL, writes (node, boot_id, batch_seq) in the SAME transaction and
 * coalesces one PROGRESS event per clan per 30 s. A batch that fails is kept and retried with the SAME sequence number, so an ambiguous commit can
 * never count twice (markBatch returns false the second time). Local state (pending batch, dirty clans) lives on the DB thread only.
 */
public final class DefaultMissionFlusher implements MissionFlusher {
    static final long FLUSH_MS = 5_000L;
    static final long PROGRESS_COALESCE_S = 30L;
    static final long RELEASE_PENDING_MS = 40_000L;
    static final int MAX_BATCH_DEDUP = 5_000;
    static final int GIVE_UP_AFTER = 12;
    static final long SEED_SWEEP_FIRST_MS = 20_000L;
    static final long SEED_SWEEP_MS = 300_000L;
    private static final UUID NIL = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final MissionCounters counters;
    private final TokenBuckets buckets;
    private final SettingsHolder settings;
    private final JsonMissionPool pool;
    private final WeekCalendar calendar;
    private final ServiceRegistry services;
    private final AuditLog audit;
    private final String bootId;

    // DB-thread state
    private long seq = 0L;
    private Batch pending;
    private final Set<Long> dirty = new HashSet<>();
    private final Map<Long, Long> lastTouch = new HashMap<>();
    private volatile boolean started;
    private long lastErrorLogMs;

    public DefaultMissionFlusher(Database db, Daos daos, MissionCounters counters, TokenBuckets buckets, SettingsHolder settings,
                                 JsonMissionPool pool, WeekCalendar calendar, ServiceRegistry services, AuditLog audit, String bootId) {
        this.db = db;
        this.daos = daos;
        this.counters = counters;
        this.buckets = buckets;
        this.settings = settings;
        this.pool = pool;
        this.calendar = calendar;
        this.services = services;
        this.audit = audit;
        this.bootId = bootId;
    }

    private static final class Batch {
        final long seq;
        final List<MissionCounters.Agg> aggs;
        final List<MissionCounters.DedupEvent> deds;
        int attempts;

        Batch(long seq, List<MissionCounters.Agg> aggs, List<MissionCounters.DedupEvent> deds) {
            this.seq = seq;
            this.aggs = aggs;
            this.deds = deds;
        }
    }

    private record Applied(int applied, int late, int dropped, int duplicates, Set<Long> touched, boolean already, Set<com.cobblegames.clans.xp.LiveXpService.Pair> pairs) {
        static final Applied ALREADY = new Applied(0, 0, 0, 0, Set.of(), true, Set.of());
    }

    @Override
    public void start() {
        if (started) return;
        started = true;
        db.executor().every(this::seedSweep, SEED_SWEEP_FIRST_MS, SEED_SWEEP_MS);
        db.executor().periodic(this::tick, Tuning.current().ms(Tuning.MISSIONS_FLUSH), () -> Tuning.current().ms(Tuning.MISSIONS_FLUSH), 2_000L, 60_000L);
    }

    /**
     * Every 5 minutes (DB thread, one short transaction): clans without missions for the current week get them, so a clan created after the week
     * opened sees its missions without having to score first. Creation seeds too; this covers clans created before that fix and any missed race.
     */
    void seedSweep() {
        try {
            seedSweepNow().whenComplete((n, e) -> {
                if (e != null) {
                    if (!Database.isUnavailable(e)) ClansMod.LOGGER.warn("[RiskersClans] misiones: barrido de siembra fallido: {}", e.toString());
                } else if (n != null && n > 0) {
                    ClansMod.LOGGER.info("[RiskersClans] misiones: {} clan(es) sin misiones de la semana recibieron las suyas", n);
                }
            });
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] misiones: barrido de siembra: {}", e.toString());
        }
    }

    /** One sweep pass; completes with the number of clans seeded (0 when frozen or the generator is absent). */
    CompletableFuture<Integer> seedSweepNow() {
        Optional<MissionGenerator> gen = services.find(MissionGenerator.class);
        if (gen.isEmpty() || settings.get().frozenAll()) return CompletableFuture.completedFuture(0);
        return db.tx(tx -> MissionSeeding.seedMissing(tx, daos, gen.get(), pool, calendar.weekIdOf(tx.now())));
    }

    private void tick() {
        try {
            long now = db.clock().nowSeconds();
            buckets.sweep(now, calendar.weekIdOf(now));
            counters.sweepPending();
            flushNow();
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] mission flush tick: {}", e.toString());
        }
    }

    @Override
    public CompletableFuture<Integer> flushNow() {
        return db.executor().submit(this::prepare).thenCompose(b -> {
            if (b == null) return CompletableFuture.completedFuture(0);
            return db.tx(tx -> apply(tx, b)).handle((r, err) -> finish(b, r, err));
        });
    }

    // ------------------------------------------------------------------ DB thread

    private Batch prepare() {
        if (pending != null) return pending;
        List<MissionCounters.Agg> aggs = counters.drainAggregates();
        List<MissionCounters.DedupEvent> deds = counters.drainDedup((int) Tuning.current().get(Tuning.MISSIONS_DEDUP_BATCH));
        if (aggs.isEmpty() && deds.isEmpty() && dirty.isEmpty()) return null;
        long s = (aggs.isEmpty() && deds.isEmpty()) ? 0L : ++seq;
        pending = new Batch(s, aggs, deds);
        return pending;
    }

    private Integer finish(Batch b, Applied r, Throwable err) {
        if (err != null) {
            b.attempts++;
            long ms = System.currentTimeMillis();
            if (ms - lastErrorLogMs > 60_000L) {
                lastErrorLogMs = ms;
                ClansMod.LOGGER.warn("[RiskersClans] misiones: volcado fallido ({} intento {}), se reintenta: {}", Database.isUnavailable(err) ? "BD no disponible" : "error", b.attempts, err.toString());
            }
            if (b.attempts >= Tuning.current().get(Tuning.MISSIONS_GIVE_UP) && !Database.isUnavailable(err)) {
                ClansMod.LOGGER.error("[RiskersClans] misiones: lote {} descartado tras {} intentos ({} + {} eventos): {}", b.seq, b.attempts, b.aggs.size(), b.deds.size(), err.toString());
                releaseLater(b);
                if (pending == b) pending = null;
            }
            return 0;
        }
        if (pending == b) pending = null;
        if (!r.already()) {
            long now = db.clock().nowSeconds();
            for (Long id : r.touched()) {
                lastTouch.put(id, now);
                dirty.remove(id);
            }
            if (lastTouch.size() > 4096) lastTouch.keySet().removeIf(id -> now - lastTouch.get(id) > 3600L);
        }
        releaseLater(b);
        // 0.1.6 live XP: AFTER the batch committed, hand the (clan, week) pairs to the reconcile (queued on this same DB thread; no-op while the mode is off)
        if (!r.already() && !r.pairs().isEmpty()) services.find(com.cobblegames.clans.xp.LiveXpService.class).ifPresent(x -> x.onProgress(r.pairs()));
        if (r.late() > 0 || r.dropped() > 0) {
            ClansMod.LOGGER.debug("[RiskersClans] misiones: lote {} aplicado={} tarde={} descartados={} duplicados={}", b.seq, r.applied(), r.late(), r.dropped(), r.duplicates());
        }
        return r.applied();
    }

    /** The DB snapshot catches up with the committed points within ~35 s (PROGRESS coalescing + poll), then the local "pending" number is released. */
    private void releaseLater(Batch b) {
        db.executor().later(() -> {
            for (MissionCounters.Agg a : b.aggs) counters.releasePending(a.clanId(), a.player(), a.type(), a.points());
            for (MissionCounters.DedupEvent e : b.deds) counters.releasePending(e.clanId(), e.player(), e.type(), e.points());
        }, Tuning.current().ms(Tuning.MISSIONS_RELEASE));
    }

    private final class Ctx {
        final int curWeek;
        final Map<Integer, Boolean> weekOpen = new HashMap<>();
        final Map<UUID, MemberRow> members = new HashMap<>();
        final Map<Long, ClanRow> clans = new HashMap<>();
        final Set<Long> seeded = new HashSet<>();
        final Set<Long> touched = new HashSet<>();
        final Set<com.cobblegames.clans.xp.LiveXpService.Pair> pairs = new HashSet<>();
        int applied, late, dropped, duplicates;

        Ctx(int curWeek) { this.curWeek = curWeek; }
    }

    private Applied apply(Tx tx, Batch b) throws SQLException {
        long now = tx.now();
        if (b.seq > 0 && !daos.weeks().markBatch(tx, tx.node(), bootId, b.seq, now)) return Applied.ALREADY;
        Ctx c = new Ctx(calendar.weekIdOf(now));
        boolean frozen = settings.get().frozenAll();
        if (!frozen) {
            for (MissionCounters.Agg a : b.aggs) applyOne(tx, c, a.player(), a.weekId(), a.type(), a.points(), 0L, "");
            for (MissionCounters.DedupEvent e : b.deds) applyOne(tx, c, e.player(), e.weekId(), e.type(), e.points(), e.key(), e.source());
        } else {
            c.dropped += b.aggs.size() + b.deds.size();
        }
        Set<Long> toTouch = new HashSet<>(c.touched);
        toTouch.addAll(dirty);
        Set<Long> touchedNow = new HashSet<>();
        for (Long id : toTouch) {
            if (now - lastTouch.getOrDefault(id, 0L) >= Tuning.current().get(Tuning.MISSIONS_COALESCE)) {
                daos.clans().touch(tx, id, EventKind.PROGRESS);
                touchedNow.add(id);
            }
        }
        for (Long id : c.touched) if (!touchedNow.contains(id)) dirty.add(id);
        if (c.late > 0 && audit != null) {
            audit.appendInTx(tx, ActorKind.SYSTEM, NIL, 0L, "late_delta_dropped", "{\"events\":" + c.late + ",\"batch\":" + b.seq + ",\"node\":\"" + tx.node() + "\"}");
        }
        return new Applied(c.applied, c.late, c.dropped, c.duplicates, touchedNow, false, c.pairs);
    }

    private void applyOne(Tx tx, Ctx c, UUID player, int weekId, com.cobblegames.clans.model.MissionType type, long points, long dedupKey, String kind) throws SQLException {
        Boolean open = c.weekOpen.get(weekId);
        if (open == null) {
            open = isOpen(tx, weekId, c.curWeek);
            c.weekOpen.put(weekId, open);
        }
        if (!open) { c.late++; return; }
        MemberRow m;
        if (c.members.containsKey(player)) {
            m = c.members.get(player);
        } else {
            m = daos.members().byUuid(tx, player).orElse(null);
            c.members.put(player, m);
        }
        if (m == null) { c.dropped++; return; }
        ClanRow clan;
        if (c.clans.containsKey(m.clanId())) {
            clan = c.clans.get(m.clanId());
        } else {
            clan = daos.clans().byId(tx, m.clanId()).orElse(null);
            c.clans.put(m.clanId(), clan);
        }
        if (clan == null || (clan.state() != ClanState.ACTIVE && clan.state() != ClanState.GRACE)) { c.dropped++; return; }
        if (weekId == c.curWeek && c.seeded.add(clan.id())) seedIfMissing(tx, clan.id(), weekId);
        if (dedupKey != 0L) {
            String k = kind == null || kind.isEmpty() ? type.name() : kind;
            if (k.length() > 24) k = k.substring(0, 24);
            if (!daos.weeks().dedup(tx, weekId, k, DedupKeys.hash16(dedupKey))) { c.duplicates++; return; }
        }
        JsonMissionPool.Def d = pool.raw(type);
        long cap = d == null ? 0L : d.perPersonWeekCap();
        daos.weeks().addProgress(tx, clan.id(), weekId, player, type, points, cap);
        c.touched.add(clan.id());
        c.pairs.add(new com.cobblegames.clans.xp.LiveXpService.Pair(clan.id(), weekId));
        c.applied++;
    }

    private boolean isOpen(Tx tx, int weekId, int curWeek) throws SQLException {
        Optional<WeekRow> w = daos.weeks().week(tx, weekId);
        if (w.isEmpty()) {
            if (weekId != curWeek) return false;
            daos.weeks().upsertWeek(tx, new WeekRow(weekId, "[]", "OPEN", tx.now(), 0L, 0L));
            return true;
        }
        return "OPEN".equals(w.get().status());
    }

    private void seedIfMissing(Tx tx, long clanId, int weekId) throws SQLException {
        Optional<MissionGenerator> gen = services.find(MissionGenerator.class);
        if (gen.isEmpty()) return;
        MissionSeeding.seed(tx, daos, gen.get(), pool, clanId, weekId);
    }

    /** Test/diagnostic: number of events still waiting in memory. */
    public int backlog() { return counters.cellCount() + counters.dedupBacklog(); }

    static List<UUID> uuids(List<MissionCounters.Agg> aggs) {
        List<UUID> out = new ArrayList<>();
        for (MissionCounters.Agg a : aggs) out.add(a.player());
        return out;
    }
}
