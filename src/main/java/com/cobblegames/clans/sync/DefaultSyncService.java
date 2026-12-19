package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.SettingRow;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SnapshotBuilder.Loaded;

import java.io.IOException;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Keeps this node's immutable snapshot equal to MariaDB (design 3.3). Every state mutation runs on the RiskersClans-DB thread; other threads
 * only read {@link SnapshotHolder} / {@link SettingsHolder} or the few volatile flags below. Nothing here ever blocks a caller.
 *
 * <p><b>Load paths.</b> {@link #fullLoad} at boot, after any DB gap, and whenever the last applied seq is below clan_meta.min_seq.
 * {@link #startPolling} then polls clan_events every sync.pollSeconds with a sync.gapRereadSeconds overlap (see {@link EventPlanner}),
 * reconciles clans.version every sync.reconcileMinutes, writes cache-snapshot.json, heartbeat-independent. {@link #refreshClans} gives
 * read-your-write: services call it after a commit and the returned future completes only after the new snapshot is published.
 *
 * <p><b>Failure behaviour.</b> A DB error marks the snapshot stale, keeps serving it, flags a full reload for the next successful contact
 * and logs at most once a minute. With no DB at boot the stale cache-snapshot.json (if any) is published instead.
 */
public final class DefaultSyncService implements SyncService {
    /** retention.eventsHours (live), never below 3 poll periods so a slow node cannot miss the events it still has to read. */
    private long trimKeepSeconds() { return Math.max(Tuning.current().get(Tuning.RETENTION_EVENTS_HOURS) * 3600L, 3L * Math.max(1, cfg.get().sync.pollSeconds)); }
    private static final long WARN_EVERY_MS = 60_000L;

    private final Database db;
    private final Daos daos;
    private final SnapshotHolder snapshot;
    private final SettingsHolder settingsHolder;
    private final Supplier<ClansConfig> cfg;
    private final ViewAssembler assembler;
    private final SnapshotFile file;
    private final RedisNotifier redis;
    private final boolean runsWorkers;
    private final Executor onDb;
    private final SnapshotBuilder builder = new SnapshotBuilder();

    // ---- DB-thread-confined state ---------------------------------------------------------------------------------------------
    private long lastSeq;
    private Set<Long> prevSeen = Set.of();
    private boolean needFull = true;
    private boolean fileTried;
    private boolean weekChangedPending;
    private int computedWeek;
    private int resolvedWeek;
    private long lastWarnMs;
    private long lastPollStartMs;
    private int maintenanceRuns;

    // ---- cross-thread flags ---------------------------------------------------------------------------------------------------
    private volatile boolean loadedOnce;
    private volatile boolean dbDown;
    private volatile long lastPollOkMs;
    private volatile boolean fileDirty;
    private final AtomicBoolean pollInFlight = new AtomicBoolean();
    private final List<com.cobblegames.clans.util.Periodic> tasks = new CopyOnWriteArrayList<>();

    public DefaultSyncService(Database db, Daos daos, SnapshotHolder snapshot, SettingsHolder settingsHolder, Supplier<ClansConfig> cfg,
                              ViewAssembler assembler, SnapshotFile file, RedisNotifier redis, boolean runsWorkers) {
        this.db = db;
        this.daos = daos;
        this.snapshot = snapshot;
        this.settingsHolder = settingsHolder;
        this.cfg = cfg;
        this.assembler = assembler;
        this.file = file;
        this.redis = redis;
        this.runsWorkers = runsWorkers;
        this.onDb = r -> db.executor().run(r::run);
    }

    // ================================================================================================================================
    // SyncService
    // ================================================================================================================================

    @Override
    public CompletableFuture<Void> fullLoad() {
        return guarded("carga completa", tx -> { fullLoadBody(tx); return null; }).handle((v, t) -> (Void) null);
    }

    @Override
    public void startPolling() {
        stop();
        ClansConfig c = cfg.get();
        DbExecutor ex = db.executor();
        // F3: every period is re-read from the live config after each run (config.json sync.*, hot-reloadable)
        ClansConfig.Sync sy = c.sync;
        tasks.add(ex.periodic(this::pollTick, Math.max(1, sy.pollSeconds) * 1000L, () -> Math.max(1, cfg.get().sync.pollSeconds) * 1000L, 1_000L, 3_600_000L));
        tasks.add(ex.periodic(this::reconcileTick, Math.max(1, sy.reconcileMinutes) * 60_000L, () -> Math.max(1, cfg.get().sync.reconcileMinutes) * 60_000L, 60_000L, 86_400_000L));
        // always armed: it does nothing while snapshotFile is false, so false -> true works without a restart
        tasks.add(ex.periodic(() -> { if (cfg.get().sync.snapshotFile) writeSnapshotFile(false); }, Math.max(5, sy.snapshotSeconds) * 1000L,
                () -> Math.max(5, cfg.get().sync.snapshotSeconds) * 1000L, 5_000L, 86_400_000L));
        if (runsWorkers) tasks.add(ex.periodic(this::maintenanceTick, sy.maintenanceFirstSeconds * 1000L, () -> Math.max(30, cfg.get().sync.maintenanceEverySeconds) * 1000L, 30_000L, 86_400_000L));
    }

    @Override
    public CompletableFuture<Void> refreshClans(Collection<Long> clanIds) {
        if (clanIds == null || clanIds.isEmpty()) return CompletableFuture.completedFuture(null);
        List<Long> ids = List.copyOf(new LinkedHashSet<>(clanIds));
        return db.<Void>read(tx -> {
            if (needFull) { fullLoadBody(tx); return null; }
            int week = resolveWeek(tx, false);
            boolean changed = applyFull(tx, ids, week);
            changed |= flushWeekChange(tx);
            if (changed || snapshot.get().stale()) publish(false);
            return null;
        }).whenCompleteAsync((v, t) -> {
            if (t != null) { onFailure("refresco", t); return; }
            dbDown = false;
            publishToRedis(ids);
        }, onDb);
    }

    @Override
    public boolean inSync() {
        if (!loadedOnce || dbDown) return false;
        long window = 3L * Math.max(1, cfg.get().sync.pollSeconds) * 1000L;
        return System.currentTimeMillis() - lastPollOkMs < window;
    }

    @Override
    public NodeState state() {
        if (!loadedOnce) {
            if (!dbDown) return NodeState.BOOTING;
            ClanSnapshot s = snapshot.get();
            return s.clans().isEmpty() && s.players().isEmpty() ? NodeState.DISABLED : NodeState.DB_DOWN;
        }
        if (dbDown) return NodeState.DB_DOWN;
        ClansConfig c = cfg.get();
        if ((c != null && c.readOnly) || settingsHolder.get().frozenAll()) return NodeState.READ_ONLY;
        return NodeState.READY;
    }

    // ================================================================================================================================
    // Extras used by SyncModule (not part of the SyncService interface)
    // ================================================================================================================================

    /** Boot, DB thread: publishes cache-snapshot.json (stale=true) so display works while the DB is still unreachable. */
    public void loadSnapshotFile() {
        if (fileTried) return;
        fileTried = true;
        if (!cfg.get().sync.snapshotFile) return;
        file.read().ifPresent(s -> {
            if (snapshot.get().clans().isEmpty()) {
                snapshot.publish(s);
                ClansMod.LOGGER.info("[RiskersClans] cache-snapshot.json cargado ({} clanes, SOLO para mostrar)", s.clans().size());
            }
        });
    }

    /** Any thread: run a poll right away (Redis hint). Coalesced with the periodic poll. */
    public void nudge() {
        db.executor().run(() -> {
            if (System.currentTimeMillis() - lastPollStartMs >= 200L) pollTick();
        });
    }

    /** Cancels the periodic tasks. */
    public void stop() {
        for (com.cobblegames.clans.util.Periodic f : tasks) f.stop();
        tasks.clear();
    }

    /** Shutdown: queue one last snapshot-file write behind whatever is already running. */
    public void flushSnapshotFileAsync() {
        db.executor().run(() -> writeSnapshotFile(true));
    }

    // ================================================================================================================================
    // Poll, reconcile, maintenance (all run on the DB thread)
    // ================================================================================================================================

    void pollTick() {
        if (!pollInFlight.compareAndSet(false, true)) return;
        lastPollStartMs = System.currentTimeMillis();
        try {
            pollOnce().whenComplete((v, t) -> pollInFlight.set(false));
        } catch (RuntimeException e) {
            pollInFlight.set(false);
        }
    }

    /** One poll, queued on the DB thread. Package-private so tests can drive it deterministically. */
    CompletableFuture<Void> pollOnce() {
        return guarded("poll", tx -> { pollBody(tx); return null; });
    }

    void reconcileTick() {
        guarded("reconcile", tx -> { reconcileBody(tx); return null; });
    }

    void maintenanceTick() {
        if (cfg.get().readOnly) return;
        int run = ++maintenanceRuns;
        db.tx(tx -> {
            daos.events().trim(tx, tx.now() - trimKeepSeconds());
            if (run % 6 == 1) daos.audit().purgeOlderThan(tx, tx.now() - Tuning.current().get(Tuning.RETENTION_AUDIT_DAYS) * 86_400L);
            return (Void) null;
        }).whenCompleteAsync((v, t) -> { if (t != null) warnLimited("mantenimiento", t); }, onDb);
    }

    private void pollBody(Tx tx) throws SQLException {
        db.clock().measure(tx.conn());
        if (needFull) { fullLoadBody(tx); return; }
        long minSeq = daos.events().minSeq(tx);
        if (lastSeq < minSeq) {
            ClansMod.LOGGER.info("[RiskersClans] seq {} < min_seq {}: carga completa", lastSeq, minSeq);
            fullLoadBody(tx);
            return;
        }
        long now = tx.now();
        List<ClanEvent> events = daos.events().since(tx, lastSeq, now - Math.max(1, cfg.get().sync.gapRereadSeconds));
        EventPlanner.Plan plan = EventPlanner.plan(events, lastSeq, prevSeen, builder::versionOf);

        boolean changed = false;
        if (plan.settingsChanged()) changed |= loadSettings(tx);
        int week = resolveWeek(tx, false);
        if (!plan.fullRefresh().isEmpty()) changed |= applyFull(tx, plan.fullRefresh(), week);
        if (!plan.progressRefresh().isEmpty()) changed |= applyProgress(tx, plan.progressRefresh(), week);
        changed |= flushWeekChange(tx);
        if (changed || snapshot.get().stale()) publish(false);

        lastSeq = plan.newLastSeq();
        prevSeen = plan.seen();
    }

    private void reconcileBody(Tx tx) throws SQLException {
        db.clock().measure(tx.conn());
        if (needFull) { fullLoadBody(tx); return; }
        boolean changed = loadSettings(tx);
        int week = resolveWeek(tx, true);
        Map<Long, Long> versions = daos.clans().versions(tx);
        List<Long> need = new ArrayList<>();
        for (Map.Entry<Long, Long> e : versions.entrySet()) {
            if (builder.versionOf(e.getKey()) < e.getValue()) need.add(e.getKey());
        }
        for (Long id : builder.ids()) {
            if (!versions.containsKey(id)) changed |= builder.remove(id);
        }
        if (!need.isEmpty()) {
            ClansMod.LOGGER.debug("[RiskersClans] reconcile: {} clanes con version distinta", need.size());
            changed |= applyFull(tx, need, week);
        }
        changed |= flushWeekChange(tx);
        if (changed || snapshot.get().stale()) publish(false);
    }

    // ================================================================================================================================
    // Loading
    // ================================================================================================================================

    private void fullLoadBody(Tx tx) throws SQLException {
        db.clock().measure(tx.conn());
        long seq0 = daos.events().maxSeq(tx);            // BEFORE the reads: anything committed later is replayed by the next poll
        loadSettings(tx);
        int week = resolveWeek(tx, true);

        List<ClanRow> rows = daos.clans().allLive(tx);
        Map<Long, List<MemberRow>> members = new HashMap<>();
        for (MemberRow m : daos.members().all(tx)) members.computeIfAbsent(m.clanId(), k -> new ArrayList<>()).add(m);
        Map<Long, List<MissionRow>> missions = new HashMap<>();
        if (week > 0) {
            for (MissionRow m : daos.weeks().missionsForWeek(tx, week)) missions.computeIfAbsent(m.clanId(), k -> new ArrayList<>()).add(m);
        }
        Map<Long, Loaded> fresh = new HashMap<>();
        for (ClanRow r : rows) {
            if (r.state() == ClanState.DISBANDED) continue;
            List<MemberWeekRow> weekMembers = week > 0 ? daos.weeks().members(tx, r.id(), week) : List.of();
            fresh.put(r.id(), new Loaded(r, members.getOrDefault(r.id(), List.of()), missions.getOrDefault(r.id(), List.of()), weekMembers));
        }
        builder.replaceAll(fresh);
        lastSeq = seq0;
        prevSeen = Set.of();
        needFull = false;
        weekChangedPending = false;
        loadedOnce = true;
        dbDown = false;
        lastPollOkMs = System.currentTimeMillis();
        publish(false);
        ClansMod.LOGGER.info("[RiskersClans] carga completa: {} clanes, seq {}, semana {}", fresh.size(), seq0, week);
    }

    /** Reloads row + members + week data for these clans; removes the ones that are gone or DISBANDED. @return true when the working set changed. */
    private boolean applyFull(Tx tx, Collection<Long> ids, int week) throws SQLException {
        if (ids.isEmpty()) return false;
        Map<Long, ClanRow> byId = new HashMap<>();
        for (ClanRow r : daos.clans().byIds(tx, ids)) byId.put(r.id(), r);
        List<Long> live = new ArrayList<>();
        for (Long id : ids) {
            ClanRow r = byId.get(id);
            if (r != null && r.state() != ClanState.DISBANDED) live.add(id);
        }
        Map<Long, List<MemberRow>> members = new HashMap<>();
        if (!live.isEmpty()) {
            for (MemberRow m : daos.members().byClanIds(tx, live)) members.computeIfAbsent(m.clanId(), k -> new ArrayList<>()).add(m);
        }
        boolean changed = false;
        for (Long id : ids) {
            ClanRow r = byId.get(id);
            if (r == null || r.state() == ClanState.DISBANDED) { changed |= builder.remove(id); continue; }
            List<MissionRow> ms = week > 0 ? daos.weeks().missions(tx, id, week) : List.of();
            List<MemberWeekRow> ws = week > 0 ? daos.weeks().members(tx, id, week) : List.of();
            changed |= builder.put(new Loaded(r, members.getOrDefault(id, List.of()), ms, ws));
        }
        return changed;
    }

    /** Reloads only missions + member points (PROGRESS / MISSIONS events). */
    private boolean applyProgress(Tx tx, Collection<Long> ids, int week) throws SQLException {
        boolean changed = false;
        for (Long id : ids) {
            if (builder.get(id) == null) continue;
            List<MissionRow> ms = week > 0 ? daos.weeks().missions(tx, id, week) : List.of();
            List<MemberWeekRow> ws = week > 0 ? daos.weeks().members(tx, id, week) : List.of();
            changed |= builder.putWeekData(id, ms, ws);
        }
        return changed;
    }

    private boolean flushWeekChange(Tx tx) throws SQLException {
        if (!weekChangedPending) return false;
        boolean changed = applyProgress(tx, builder.ids(), resolvedWeek);
        weekChangedPending = false;
        return changed;
    }

    /** @return true when the settings differ from what was published */
    private boolean loadSettings(Tx tx) throws SQLException {
        Map<String, String> raw = new HashMap<>();
        for (SettingRow r : daos.settings().all(tx)) raw.put(r.key(), r.value());
        ClanSettings fresh = new ClanSettings(raw);
        ClanSettings old = settingsHolder.get();
        if (fresh.raw().equals(old.raw())) return false;
        if (fresh.frozenAll() != old.frozenAll()) {
            ClansMod.LOGGER.warn("[RiskersClans] kill-switch frozen_all={} (recibido de la BD)", fresh.frozenAll());
        }
        settingsHolder.publish(fresh);
        return true;
    }

    /**
     * Which week's missions to show: the current Chile week once its clan_weeks row exists, otherwise the previous one (the new week opens
     * a few minutes after Monday 00:00). When the answer changes, week data of every clan is reloaded by flushWeekChange.
     */
    private int resolveWeek(Tx tx, boolean force) throws SQLException {
        int computed = WeekIds.current(db.clock().nowSeconds(), zone());
        if (!force && computed == computedWeek && resolvedWeek == computed) return resolvedWeek;
        int resolved = daos.weeks().week(tx, computed).isPresent() ? computed : WeekIds.previous(computed);
        computedWeek = computed;
        if (resolved != resolvedWeek) {
            boolean first = resolvedWeek == 0;
            resolvedWeek = resolved;
            if (!first) weekChangedPending = true;
        }
        return resolvedWeek;
    }

    private ZoneId zone() {
        try { return ZoneId.of(cfg.get().timezone); } catch (RuntimeException e) { return ZoneId.of("America/Santiago"); }
    }

    private void publish(boolean stale) {
        ClanSnapshot s = builder.build(assembler, settingsHolder.get(), lastSeq, db.clock().nowMillis(), stale);
        snapshot.publish(s);
        fileDirty = true;
    }

    // ================================================================================================================================
    // Failure handling, snapshot file, redis
    // ================================================================================================================================

    /** Runs the body as an auto-commit read and, ON THE DB THREAD, records success or failure. The future still carries the original outcome. */
    private CompletableFuture<Void> guarded(String what, TxBody<Void> body) {
        return db.read(body).whenCompleteAsync((v, t) -> {
            if (t == null) dbDown = false; else onFailure(what, t);
        }, onDb);
    }

    private void onFailure(String what, Throwable t) {
        Throwable c = unwrap(t);
        dbDown = true;
        needFull = true;
        warnLimited(what, c);
        if (!fileTried) loadSnapshotFile();
        ClanSnapshot s = snapshot.get();
        if (!s.stale()) {
            snapshot.publish(new ClanSnapshot(s.players(), s.clans(), s.clanIdByNameKey(), s.ranking(), s.lastSeq(), s.builtAtMs(), true));
        }
    }

    private void warnLimited(String what, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastWarnMs < WARN_EVERY_MS) return;
        lastWarnMs = now;
        Throwable c = unwrap(t);
        if (Database.isUnavailable(c)) {
            ClansMod.LOGGER.warn("[RiskersClans] sync ({}): base de datos no disponible, se sirve la cache: {}", what, c.toString());
        } else {
            ClansMod.LOGGER.error("[RiskersClans] sync ({}) fallo: {}", what, c.toString(), c);
        }
    }

    private static Throwable unwrap(Throwable t) {
        Throwable c = t;
        while (c instanceof CompletionException && c.getCause() != null) c = c.getCause();
        return c;
    }

    /** DB thread. Writes only a fresh, non-stale snapshot (a stale one must never overwrite a good file). */
    void writeSnapshotFile(boolean force) {
        if (!force && !fileDirty) return;
        if (!loadedOnce || dbDown || !cfg.get().sync.snapshotFile) return;
        ClanSnapshot s = snapshot.get();
        if (s.stale()) return;
        fileDirty = false;
        try {
            file.write(s);
        } catch (IOException | RuntimeException e) {
            fileDirty = true;
            warnLimited("cache-snapshot.json", e);
        }
    }

    private void publishToRedis(List<Long> ids) {
        try {
            ClanSnapshot s = snapshot.get();
            for (Long id : ids) redis.publish(id, s.clan(id).map(v -> v.version()).orElse(0L));
        } catch (RuntimeException e) {
            warnLimited("redis", e);
        }
    }
}
