package com.cobblegames.clans.prize;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.PrizeRow;
import com.cobblegames.clans.model.PrizeState;
import com.cobblegames.clans.peer.CourierPort;
import com.cobblegames.clans.peer.CourierResult;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.week.WeekCalendar;
import com.cobblegames.clans.week.WeekJson;
import com.cobblegames.clans.week.WeekTuning;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Courier prize worker. Runs on ONE node (the one with courier.enabled, survival), claims ONE row at a time (never a batch), throttled to
 * courier.perMinute sends per rolling minute. Per row, and each marker is committed BEFORE the next action so a crash is always classified:
 * <ol>
 *   <li>claimed (step 1, SENDING, lease 90 s)</li>
 *   <li>LP temp node {@code riskers.clans.courier.<uuid>} granted and verified visible, then step 2</li>
 *   <li>step 3 committed, THEN the console command is sent (one recipient)</li>
 *   <li>the output decides: SENT; limit to DEFERRED (retry later); definite failure to FAILED ("0 players" = offline, DEFERRED); unknown to UNCERTAIN</li>
 * </ol>
 * An expired lease with step &lt; 3 goes back to PENDING (the node is swept); step 3 becomes UNCERTAIN and is NEVER resent automatically (only
 * {@code PrizeService.adminResend}). Boot (after 5 s) and every 10 minutes a sweep removes orphaned {@code riskers.clans.courier.*} nodes, but only
 * while no send is in flight (the sweep and a send share one busy flag), so it can never revoke the node of a send in progress.
 * Nothing here blocks: JDBC goes through Database futures, LuckPerms and Courier are futures, state flags are atomics.
 */
public final class DefaultPrizeWorker implements PrizeWorker {
    static final long LEASE_S = 90L;
    static final long SWEEP_MS = 10L * 60_000L;
    static final long BOOT_SWEEP_MS = 5_000L;
    static final long DEFAULT_MAX_AGE_DAYS = 21L;

    /** courier.perMinute (live): one send every 60/perMinute s, never faster than every 2 s. */
    static long tickMs(ClansConfig cfg) { return Math.max(2_000L, 60_000L / Math.max(1, cfg.courier.perMinute)); }

    private ClansConfig cfg() { return config.current(); }

    private static long leaseS() { return Tuning.current().get(Tuning.PRIZES_LEASE); }

    private static final UUID NIL = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final LuckPermsPort lp;
    private final CourierPort courier;
    private final AuditLog audit;
    private final WeekCalendar calendar;

    private final AtomicBoolean busy = new AtomicBoolean();
    private final ConcurrentLinkedDeque<Long> sentAtMs = new ConcurrentLinkedDeque<>();
    private final List<Runnable> tasks = new ArrayList<>();
    private volatile boolean warnedUnavailable;
    private volatile boolean started;

    public DefaultPrizeWorker(Database db, Daos daos, SettingsHolder settings, ConfigManager config, LuckPermsPort lp, CourierPort courier,
                              AuditLog audit, WeekCalendar calendar) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.config = config;
        this.lp = lp;
        this.courier = courier;
        this.audit = audit;
        this.calendar = calendar;
    }

    @Override
    public synchronized void start() {
        if (started) return;
        started = true;


        var pt = db.executor().periodic(this::tick, 15_000L, () -> tickMs(config.current()), 2_000L, 60_000L); tasks.add(pt::stop);
        var bs = db.executor().later(this::sweep, Tuning.current().ms(Tuning.PRIZES_BOOT_SWEEP)); tasks.add(() -> bs.cancel(false));
        var ps = db.executor().periodic(this::sweep, Tuning.current().ms(Tuning.PRIZES_SWEEP_EVERY), () -> Tuning.current().ms(Tuning.PRIZES_SWEEP_EVERY), 60_000L, 86_400_000L); tasks.add(ps::stop);
    }

    @Override
    public synchronized void stop() {
        for (Runnable f : tasks) f.run();
        tasks.clear();
        started = false;
    }

    // ------------------------------------------------------------------ scheduling

    private boolean usable(ClansConfig cfg) {
        if (!cfg.courier.enabled) return false;   // switched off (live): silent, nothing to warn about
        boolean ok = courier.available() && lp.available();
        if (!ok && !warnedUnavailable) {
            warnedUnavailable = true;
            ClansMod.LOGGER.warn("[RiskersClans] cola de premios en espera: Courier o LuckPerms no disponibles en este nodo");
        }
        if (ok) warnedUnavailable = false;
        return ok;
    }

    void tick() {
        ClansConfig cfg = config.current();
        if (!usable(cfg)) return;
        if (settings.get().frozenAll() || cfg.readOnly) return;
        long nowMs = System.currentTimeMillis();
        Long head;
        while ((head = sentAtMs.peekFirst()) != null && nowMs - head > 60_000L) sentAtMs.pollFirst();
        if (sentAtMs.size() >= Math.max(1, cfg.courier.perMinute)) return;
        if (!busy.compareAndSet(false, true)) return;
        runOnce(cfg).whenComplete((v, e) -> {
            busy.set(false);
            if (e != null) ClansMod.LOGGER.warn("[RiskersClans] premios: {}", e.toString());
        });
    }

    private void sweep() {
        ClansConfig cfg = config.current();
        if (!usable(cfg)) return;
        if (!busy.compareAndSet(false, true)) return;
        sweepIfNoneSending(cfg.courier.lpNodePrefix).whenComplete((n, e) -> {
            busy.set(false);
            if (e != null) ClansMod.LOGGER.warn("[RiskersClans] barrido de nodos LP: {}", e.toString());
            else if (n != null && n > 0) ClansMod.LOGGER.info("[RiskersClans] barrido: {} nodos LP huerfanos de Courier retirados", n);
        });
    }

    /** LP is shared by every node: revoking the Courier nodes while ANY node is mid-send would break that send, so sweep only when nothing is SENDING. */
    private CompletableFuture<Integer> sweepIfNoneSending(String prefix) {
        return db.read(tx -> {
            try (java.sql.PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_prizes WHERE state='SENDING' AND lease_until>?")) {
                ps.setLong(1, tx.now());
                try (java.sql.ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
            }
        }).thenCompose(n -> n > 0 ? CompletableFuture.completedFuture(0) : lp.sweepNodes(prefix));
    }

    // ------------------------------------------------------------------ one row

    private CompletableFuture<Void> runOnce(ClansConfig cfg) {
        String prefix = cfg.courier.lpNodePrefix;
        return db.tx(tx -> daos.prizes().recoverExpired(tx, tx.now()))
                .thenCompose(recovered -> recovered > 0 ? sweepIfNoneSending(prefix).thenApply(x -> (Void) null) : CompletableFuture.<Void>completedFuture(null))
                .thenCompose(x -> db.tx(tx -> daos.prizes().claimOne(tx, tx.node(), tx.now() + leaseS(), tx.now())))
                .thenCompose(claimed -> claimed.isPresent() ? send(cfg, claimed.get()) : CompletableFuture.<Void>completedFuture(null));
    }

    private CompletableFuture<Void> send(ClansConfig cfg, PrizeRow row) {
        ClanSettingsView view = new ClanSettingsView(settings);
        String preset = presetOf(row);
        if (preset.isEmpty()) return finish(row, PrizeState.FAILED, "sin preset en el payload");
        if (expired(row, view)) return finish(row, PrizeState.FAILED, "premio caducado");
        String node = cfg.courier.lpNodePrefix + row.uuid();
        return lp.grantNode(row.uuid(), node).thenCompose(granted -> {
            if (!Boolean.TRUE.equals(granted)) return defer(row, cfg().courier.parse.retryNoNodeSeconds, "no se pudo conceder el nodo LP");
            return lp.visible(row.uuid(), node).thenCompose(visible -> {
                if (!Boolean.TRUE.equals(visible)) return lp.revokeNode(row.uuid(), node).thenCompose(r -> defer(row, cfg().courier.parse.retryNoNodeSeconds, "LP no ve el nodo"));
                return db.tx(tx -> daos.prizes().setStep(tx, row.id(), 2, tx.now() + leaseS())).thenCompose(ok2 -> {
                    if (!ok2) return lp.revokeNode(row.uuid(), node).thenApply(r -> (Void) null);
                    // step 3 is committed BEFORE the command: a crash from here on can only end in UNCERTAIN, never in a second send
                    return db.tx(tx -> daos.prizes().setStep(tx, row.id(), 3, tx.now() + leaseS())).thenCompose(ok3 -> {
                        if (!ok3) return lp.revokeNode(row.uuid(), node).thenApply(r -> (Void) null);
                        return dispatch(row, preset, node);
                    });
                });
            });
        }).exceptionallyCompose(err -> {
            ClansMod.LOGGER.warn("[RiskersClans] premio {}: {}", row.id(), err.toString());
            lp.revokeNode(row.uuid(), node);
            // Before step 3 nothing was sent: give the row back with a delay. (After step 3 dispatch() handles its own failures.)
            return defer(row, 300L, "error: " + err);
        });
    }

    private CompletableFuture<Void> dispatch(PrizeRow row, String preset, String node) {
        sentAtMs.addLast(System.currentTimeMillis());
        CompletableFuture<CourierResult> sent;
        try {
            sent = courier.sendPreset(preset, node);
        } catch (RuntimeException e) {
            sent = CompletableFuture.completedFuture(new CourierResult(CourierResult.Status.UNKNOWN, e.toString()));
        }
        return sent.handle((r, err) -> err != null ? new CourierResult(CourierResult.Status.UNKNOWN, String.valueOf(err)) : r)
                .thenCompose(r -> settle(row, node, r))
                // From step 3 on a failure must NEVER release the row: it stays SENDING and its lease expiry turns it into UNCERTAIN.
                .exceptionally(err -> {
                    ClansMod.LOGGER.warn("[RiskersClans] premio {} enviado pero no se pudo registrar ({}): quedara UNCERTAIN al vencer el lease", row.id(), err.toString());
                    return null;
                });
    }

    private CompletableFuture<Void> settle(PrizeRow row, String node, CourierResult r) {
        lp.revokeNode(row.uuid(), node);   // best effort; the periodic sweep catches a failure
        String out = r == null || r.output() == null ? "" : r.output();
        CourierResult.Status st = r == null ? CourierResult.Status.UNKNOWN : r.status();
        return switch (st) {
            case SENT -> finish(row, PrizeState.SENT, out);
            case LIMIT -> defer(row, limitDelaySeconds(out, cfg().courier.parse), "limite de Courier: " + out);
            case FAILED -> cfg().courier.parse.zero().matcher(out).find() ? defer(row, cfg().courier.parse.retryOfflineSeconds, "el jugador no esta conectado") : finish(row, PrizeState.FAILED, out);
            case UNKNOWN -> finish(row, PrizeState.UNCERTAIN, out);
        };
    }

    // ------------------------------------------------------------------ state writes

    private CompletableFuture<Void> finish(PrizeRow row, PrizeState state, String detail) {
        return db.tx(tx -> {
            if (!daos.prizes().finish(tx, row.id(), state)) {
                ClansMod.LOGGER.warn("[RiskersClans] premio {}: ya no es mio ({}), otro nodo tomo el lease", row.id(), state);
                return (Void) null;
            }
            audit(tx, row, "prize_" + state.name().toLowerCase(java.util.Locale.ROOT), detail);
            return (Void) null;
        });
    }

    /** DEFERRED rows use lease_until as the "due again at" time: set it first (setStep), then mark the state. */
    private CompletableFuture<Void> defer(PrizeRow row, long delaySeconds, String detail) {
        return db.tx(tx -> {
            if (!daos.prizes().setStep(tx, row.id(), 0, tx.now() + delaySeconds)) return (Void) null;   // not mine anymore
            daos.prizes().finish(tx, row.id(), PrizeState.DEFERRED);
            audit(tx, row, "prize_deferred", detail);
            return (Void) null;
        });
    }

    private void audit(com.cobblegames.clans.db.Tx tx, PrizeRow row, String action, String detail) throws java.sql.SQLException {
        if (audit == null) return;
        JsonObject o = new JsonObject();
        o.addProperty("prize", row.id());
        o.addProperty("player", row.uuid().toString());
        o.addProperty("kind", row.kind());
        o.addProperty("detail", detail == null ? "" : detail.length() > 300 ? detail.substring(0, 300) : detail);
        audit.appendInTx(tx, ActorKind.SYSTEM, NIL, row.clanId(), action, o.toString());
    }

    // ------------------------------------------------------------------ pure helpers (unit tested)

    static String presetOf(PrizeRow row) {
        JsonObject o = WeekJson.obj(row.payloadJson());
        return o.has("preset") && o.get("preset").isJsonPrimitive() ? o.get("preset").getAsString().trim() : "";
    }

    /** minute limit: retry shortly; hour limit: 20 minutes; anything else (daily): an hour. */
    static long limitDelaySeconds(String output) { return limitDelaySeconds(output, new ClansConfig.Parse()); }

    static long limitDelaySeconds(String output, ClansConfig.Parse pc) {
        String l = output == null ? "" : output.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("minute")) return pc.retryLimitMinuteSeconds;
        if (l.contains("hour")) return pc.retryLimitHourSeconds;
        return pc.retryLimitDefaultSeconds;
    }

    private boolean expired(PrizeRow row, ClanSettingsView view) {
        long days = view.maxAgeDays();
        long start = calendar.startOf(row.weekId());
        return db.clock().nowSeconds() > start + days * 86_400L;
    }

    /** Small adapter so the age limit reads the live settings holder. */
    private record ClanSettingsView(SettingsHolder holder) {
        long maxAgeDays() { return WeekTuning.num(holder.get(), WeekTuning.PRIZE_MAX_AGE_DAYS, DEFAULT_MAX_AGE_DAYS); }
    }

    /** For diagnostics. */
    public int sentLastMinute() { return sentAtMs.size(); }

}
