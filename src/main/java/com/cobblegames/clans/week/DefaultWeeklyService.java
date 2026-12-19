package com.cobblegames.clans.week;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.mission.MissionSeeding;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.JobRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.util.SingleThread;
import com.cobblegames.clans.util.Periodic;
import com.cobblegames.clans.config.Tuning;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owner of the weekly cycle. A scheduler tick (every 60 s, on the dedicated RiskersClans-Week thread, only on workers nodes) opens the current week
 * when it does not exist, then closes every week whose close time passed (catch-up after a restart that crossed Monday: the oldest unclosed week
 * first). Each step is a (week, step) lease with a monotonically increasing epoch (TTL 120 s, renewed by every batch transaction); every batch
 * transaction re-checks the epoch, so a stalled former owner stops before mutating. A failed step is marked FAILED, retried after 5 minutes (or by
 * /clanadmin semana reintentar).
 * <p>Blocking: the Week thread waits on the DB thread (CloseStepHandler.run is synchronous). Nothing here ever runs on the server thread.
 */
public final class DefaultWeeklyService implements WeeklyService {
    static final long LEASE_TTL_S = 120L;
    static final long RETRY_AFTER_FAIL_S = 300L;
    static final int LOOKBACK_WEEKS = 8;
    private static final UUID NIL = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final WeekCalendar calendar;
    private final ServiceRegistry services;
    private final Map<CloseStep, AbstractStep> handlers = new EnumMap<>(CloseStep.class);
    private final MissionGenerator generator;
    private final MissionPool pool;
    private final SingleThread weekThread = new SingleThread("RiskersClans-Week");
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile Periodic tickTask;
    private final Map<Integer, Long> retryNotBefore = new ConcurrentHashMap<>();
    private volatile java.util.function.BooleanSupplier paused = () -> false;

    public DefaultWeeklyService(Database db, Daos daos, SettingsHolder settings, WeekCalendar calendar, ServiceRegistry services,
                                List<CloseStepHandler> stepHandlers, MissionGenerator generator, MissionPool pool) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.calendar = calendar;
        this.services = services;
        this.generator = generator;
        this.pool = pool;
        for (CloseStepHandler h : stepHandlers) {
            if (h instanceof AbstractStep a) handlers.put(h.step(), a);
        }
    }

    @Override
    public void start() {
        tickTask = new Periodic(weekThread::schedule, this::tick, () -> Tuning.current().ms(Tuning.WEEK_TICK), 10_000L, 3_600_000L).start(Tuning.current().ms(Tuning.WEEK_FIRST_TICK));
    }

    public void stop() { Periodic t = tickTask; if (t != null) t.stop(); weekThread.close(); }

    /** config readOnly: the scheduler does nothing while true. */
    public void paused(java.util.function.BooleanSupplier s) { this.paused = s == null ? () -> false : s; }

    // ------------------------------------------------------------------ scheduler

    private void tick() {
        if (paused.getAsBoolean() || !running.compareAndSet(false, true)) return;
        try {
            long now = db.clock().nowSeconds();
            int cur = calendar.weekIdOf(now);
            openIfMissing(cur);
            for (int w : unclosedWeeks(cur)) {
                if (calendar.closeAt(w) > now) continue;
                Long notBefore = retryNotBefore.get(w);
                if (notBefore != null && notBefore > now) continue;
                if (!closeWeek(w)) break;                 // lease busy elsewhere or failure: try again next tick, keep the order
            }
        } catch (Exception e) {
            if (!Database.isUnavailable(e)) ClansMod.LOGGER.warn("[RiskersClans] ciclo semanal: {}", e.toString());
        } finally {
            running.set(false);
        }
    }

    /** First week after launch (or after a long outage): give the week a row and every live clan its missions. Singleton by lease (step 0). */
    private void openIfMissing(int cur) throws Exception {
        if (generator == null) return;
        DbCalls.tx(db, tx -> {
            if (daos.weeks().week(tx, cur).isPresent()) return null;
            Optional<Long> epoch = daos.jobs().acquire(tx, cur, 0, tx.node(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL));
            if (epoch.isEmpty()) return null;
            if (daos.weeks().week(tx, cur).isPresent()) return null;
            for (ClanRow clan : daos.clans().allLive(tx)) {
                if (clan.state() == ClanState.ACTIVE || clan.state() == ClanState.GRACE) MissionSeeding.seed(tx, daos, generator, pool, clan.id(), cur);
            }
            daos.weeks().upsertWeek(tx, new WeekRow(cur, DefaultMissionGenerator.missionSetJson(cur, pool), "OPEN", tx.now(), 0L, 0L));
            daos.jobs().finish(tx, cur, 0, epoch.get(), "DONE");
            ClansMod.LOGGER.info("[RiskersClans] semana {} abierta", cur);
            return null;
        });
    }

    /** Weeks (oldest first) that exist and are not CLOSED, before the current one. */
    private List<Integer> unclosedWeeks(int cur) throws Exception {
        return DbCalls.read(db, tx -> {
            List<Integer> out = new ArrayList<>();
            int w = cur;
            for (int i = 0; i < Tuning.current().get(Tuning.WEEK_LOOKBACK); i++) {
                w = calendar.previous(w);
                Optional<WeekRow> row = daos.weeks().week(tx, w);
                if (row.isPresent() && !"CLOSED".equals(row.get().status())) out.add(0, w);
            }
            return out;
        });
    }

    // ------------------------------------------------------------------ closing

    /** Runs S1..S7 for the week, skipping steps already DONE. @return true when the week ended CLOSED. */
    boolean closeWeek(int w) throws Exception {
        Map<Integer, String> states = jobStates(w);
        for (CloseStep step : CloseStep.values()) {
            int stepNo = AbstractStep.jobStep(step);
            if ("DONE".equals(states.get(stepNo))) continue;
            Optional<Long> epoch = DbCalls.tx(db, tx -> daos.jobs().acquire(tx, w, stepNo, tx.node(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL)));
            if (epoch.isEmpty()) return false;
            if (!runStep(w, step, epoch.get())) return false;
        }
        Map<Integer, String> after = jobStates(w);
        for (CloseStep step : CloseStep.values()) {
            if (!"DONE".equals(after.get(AbstractStep.jobStep(step)))) return false;   // never CLOSED unless all steps are DONE
        }
        DbCalls.tx(db, tx -> {
            WeekRow cur = daos.weeks().week(tx, w).orElse(new WeekRow(w, "[]", "SEALED", calendar.startOf(w), 0L, tx.now()));
            daos.weeks().upsertWeek(tx, new WeekRow(w, cur.missionSetJson(), "CLOSED", cur.openedAt(), tx.now(), cur.sealedAt()));
            return null;
        });
        retryNotBefore.remove(w);
        ClansMod.LOGGER.info("[RiskersClans] semana {} cerrada", w);
        return true;
    }

    /** One step with an already acquired epoch. Marks DONE or FAILED. @return true on DONE. */
    private boolean runStep(int w, CloseStep step, long epoch) throws Exception {
        int stepNo = AbstractStep.jobStep(step);
        AbstractStep handler = handlers.get(step);
        if (handler == null) throw new IllegalStateException("sin manejador para " + step);
        try {
            handler.run(new CloseContext(db, w, epoch, false, settings, services));
        } catch (LeaseLostException lost) {
            ClansMod.LOGGER.warn("[RiskersClans] {}", lost.getMessage());
            return false;
        } catch (Exception e) {
            ClansMod.LOGGER.error("[RiskersClans] cierre de la semana {} fallo en {}: {}", w, step, e.toString());
            try {
                DbCalls.tx(db, tx -> {
                    daos.jobs().finish(tx, w, stepNo, epoch, "FAILED");
                    return null;
                });
            } catch (Exception ignored) {
                // the lease simply expires
            }
            retryNotBefore.put(w, db.clock().nowSeconds() + Tuning.current().get(Tuning.WEEK_RETRY_AFTER_FAIL));
            audit(w, "week_step_failed", "{\"week\":" + w + ",\"step\":\"" + step + "\",\"error\":\"" + clean(e.toString()) + "\"}");
            services.find(Notifier.class).ifPresent(n -> n.toStaff(Text.literal(com.cobblegames.clans.membership.MembershipMessages.line("admin.week_failed_alert", "semana", w, "paso", step,
                    "minutos", Tuning.current().get(Tuning.WEEK_RETRY_AFTER_FAIL) / 60L)).formatted(Formatting.RED)));
            return false;
        }
        // Fenced: a node that lost the lease while the step ran must not mark it DONE nor go on to the next step.
        boolean finished = DbCalls.tx(db, tx -> {
            if (!daos.jobs().holdsEpoch(tx, w, stepNo, epoch)) return false;
            daos.jobs().finish(tx, w, stepNo, epoch, "DONE");
            return true;
        });
        if (!finished) ClansMod.LOGGER.warn("[RiskersClans] semana {} paso {}: lease perdido al terminar, otro nodo continua", w, step);
        return finished;
    }

    private Map<Integer, String> jobStates(int w) throws Exception {
        return DbCalls.read(db, tx -> {
            Map<Integer, String> m = new HashMap<>();
            for (JobRow j : daos.jobs().forWeek(tx, w)) m.put(j.step(), j.state());
            return m;
        });
    }

    private void audit(int w, String action, String detail) {
        services.find(AuditLog.class).ifPresent(a -> a.append(ActorKind.SYSTEM, NIL, 0L, action, detail));
    }

    private static String clean(String s) { return s.replace('"', '\'').replace('\n', ' '); }

    // ------------------------------------------------------------------ admin API

    @Override
    public CompletableFuture<WeekStatus> status() {
        return db.read(tx -> {
            int w = calendar.weekIdOf(tx.now());
            // report the oldest unclosed week if there is one (the interesting one), else the current week
            int pick = w;
            int probe = w;
            for (int i = 0; i < Tuning.current().get(Tuning.WEEK_LOOKBACK); i++) {
                probe = calendar.previous(probe);
                Optional<WeekRow> row = daos.weeks().week(tx, probe);
                if (row.isPresent() && !"CLOSED".equals(row.get().status())) pick = probe;
            }
            return statusOf(tx, pick);
        });
    }

    private WeekStatus statusOf(Tx tx, int w) throws java.sql.SQLException {
        String st = daos.weeks().week(tx, w).map(WeekRow::status).orElse("NO_EXISTE");
        return new WeekStatus(w, st, daos.jobs().forWeek(tx, w), calendar.closeAt(w));
    }

    @Override
    public CompletableFuture<WeekStatus> simulate(int weekId) {
        return weekThread.submit(() -> simulateBlocking(weekId));
    }

    /** Dry-run marker thrown at the end of the simulation transaction so it rolls back; carries the report. */
    private static final class DryRunDone extends RuntimeException {
        final String report;

        DryRunDone(String report) {
            super("dry run", null, false, false);
            this.report = report;
        }
    }

    private WeekStatus simulateBlocking(int w) throws Exception {
        Optional<WeekRow> row = DbCalls.read(db, tx -> daos.weeks().week(tx, w));
        if (row.isEmpty()) return statusBlocking(w, "SIMULACRO: la semana no existe");
        if ("CLOSED".equals(row.get().status())) return statusBlocking(w, "SIMULACRO: la semana ya esta cerrada");
        Map<Integer, String> prior = jobStates(w);
        Map<CloseStep, Long> epochs = new EnumMap<>(CloseStep.class);
        String report;
        try {
            for (CloseStep step : CloseStep.values()) {
                Optional<Long> ep = DbCalls.tx(db, tx -> daos.jobs().acquire(tx, w, AbstractStep.jobStep(step), tx.node(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL)));
                if (ep.isEmpty()) return statusBlocking(w, "SIMULACRO: otro nodo tiene el lease de " + step);
                epochs.put(step, ep.get());
            }
            try {
                DbCalls.tx(db, tx -> {
                    StringBuilder sb = new StringBuilder();
                    for (CloseStep step : CloseStep.values()) {
                        AbstractStep h = handlers.get(step);
                        if (h == null) continue;
                        h.runAll(tx, new CloseContext(db, w, epochs.get(step), true, settings, services));
                        sb.append(step).append(h.stats()).append(' ');
                    }
                    throw new DryRunDone(sb.toString().trim());
                });
                report = "sin informe";
            } catch (DryRunDone done) {
                report = done.report;
            }
        } finally {
            for (Map.Entry<CloseStep, Long> e : epochs.entrySet()) {
                int stepNo = AbstractStep.jobStep(e.getKey());
                String restore = "DONE".equals(prior.get(stepNo)) ? "DONE" : "PENDING";
                try {
                    DbCalls.tx(db, tx -> {
                        daos.jobs().finish(tx, w, stepNo, e.getValue(), restore);
                        return null;
                    });
                } catch (Exception ignored) {
                    // lease expires by itself
                }
            }
        }
        return statusBlocking(w, "SIMULACRO OK (nada guardado): " + report);
    }

    private WeekStatus statusBlocking(int w, String text) throws Exception {
        WeekStatus s = DbCalls.read(db, tx -> statusOf(tx, w));
        return new WeekStatus(s.weekId(), text, s.jobs(), s.closeAt());
    }

    @Override
    public CompletableFuture<WeekStatus> forceClose(int weekId) {
        return weekThread.submit(() -> {
            Optional<WeekRow> row = DbCalls.read(db, tx -> daos.weeks().week(tx, weekId));
            if (row.isEmpty()) return statusBlocking(weekId, "NO_EXISTE");
            boolean ok = closeWeek(weekId);
            WeekStatus s = DbCalls.read(db, tx -> statusOf(tx, weekId));
            return ok ? s : new WeekStatus(s.weekId(), s.status() + " (incompleta: lease ocupado o paso fallido)", s.jobs(), s.closeAt());
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> retryStep(int weekId, CloseStep step) {
        return weekThread.submit(() -> {
            Optional<Long> epoch = DbCalls.tx(db, tx -> daos.jobs().acquire(tx, weekId, AbstractStep.jobStep(step), tx.node(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL)));
            if (epoch.isEmpty()) return Result.<Ack>err(ErrorCode.CONFLICT, "otro nodo tiene el lease");
            retryNotBefore.remove(weekId);
            return runStep(weekId, step, epoch.get()) ? Result.ok(Ack.OK) : Result.<Ack>err(ErrorCode.INTERNAL, "el paso fallo, ver el registro");
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> reopen(int weekId) {
        return weekThread.submit(() -> {
            Optional<WeekRow> row = DbCalls.read(db, tx -> daos.weeks().week(tx, weekId));
            if (row.isEmpty()) return Result.<Ack>err(ErrorCode.NOT_FOUND);
            Map<CloseStep, Long> epochs = new EnumMap<>(CloseStep.class);
            for (CloseStep step : CloseStep.values()) {
                Optional<Long> ep = DbCalls.tx(db, tx -> daos.jobs().acquire(tx, weekId, AbstractStep.jobStep(step), tx.node(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL)));
                if (ep.isEmpty()) return Result.<Ack>err(ErrorCode.CONFLICT, "otro nodo tiene el lease de " + step);
                epochs.put(step, ep.get());
            }
            DbCalls.tx(db, tx -> {
                WeekRow w = row.get();
                daos.weeks().upsertWeek(tx, new WeekRow(w.weekId(), w.missionSetJson(), "OPEN", w.openedAt(), 0L, 0L));
                for (Map.Entry<CloseStep, Long> e : epochs.entrySet()) daos.jobs().finish(tx, weekId, AbstractStep.jobStep(e.getKey()), e.getValue(), "PENDING");
                return null;
            });
            retryNotBefore.remove(weekId);
            audit(weekId, "week_reopened", "{\"week\":" + weekId + "}");
            return Result.ok(Ack.OK);
        });
    }
}
