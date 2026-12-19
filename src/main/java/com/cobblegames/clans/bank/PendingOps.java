package com.cobblegames.clans.bank;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.peer.EconomyResult;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tax.ClanRowEdit;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The money state machine shared by deposits and clan creation (design 6.5). Impactor is touched ONLY here, always from the economy
 * thread, and never with a blocking wait: every step is a future continuation.
 *
 * <pre>
 * ledger row       PENDING (step 0)  --withdraw SUCCESS--> PENDING (step 1) --credit tx--> APPLIED
 *                        |                  FAILED                                 |  clan gone / not member / error
 *                        v                  AMBIGUOUS                              v
 *                     ABORTED            NEEDS_REVIEW                  REFUND row PENDING (REF:{op}) --deposit--> APPLIED
 *                                                                                          FAILED x3 / AMBIGUOUS --> NEEDS_REVIEW
 * </pre>
 * Per-op in-memory stage (this node only): 0 withdrawing, 1 withdrawn (credit pending), 2 refund deposit ISSUED (outcome unknown),
 * 3 refund deposit succeeded (ledger update pending), 4 finished. An unknown PENDING row after a crash is never auto-credited blindly:
 * step 1 in the ledger proves the withdraw happened; step 0 goes to NEEDS_REVIEW.
 */
final class PendingOps {
    static final long RECOVER_AGE_SECONDS = 120L;
    /** A node silent for this long (heartbeat every 30 s) is considered dead for ledger adoption. */
    static final long ORPHAN_SILENCE_SECONDS = 600L;
    static final long ECONOMY_TIMEOUT_SECONDS = 30L;
    static final int CREDIT_RETRIES = 3;
    static final int REFUND_ATTEMPTS = 3;
    static final long RETRY_DELAY_SECONDS = 2L;
    static final UUID SYSTEM = new UUID(0L, 0L);

    /** Everything needed to finish a CREATE after the debit (kept in memory only; lost on crash, then the debit is refunded). */
    record CreateData(String name, String nameKey, String tagText, String tagKey, String tagSpecJson, String tagRenderJson,
                      String playerName, boolean onlineMode) {}

    static final class Op {
        final String opId;
        final LedgerKind kind;
        final UUID uuid;
        final long clanId;
        final long amount;
        volatile int stage;
        /** True once a refund was started for this op: the original row is ABORTED, so recovery must continue the REFUND, never re-credit. */
        volatile boolean refunding;
        final AtomicBoolean busy = new AtomicBoolean(true);
        volatile CreateData create;

        Op(String opId, LedgerKind kind, UUID uuid, long clanId, long amount) {
            this.opId = opId;
            this.kind = kind;
            this.uuid = uuid;
            this.clanId = clanId;
            this.amount = amount;
        }

        String refundOpId() { return "REF-" + opId; }
        String refundIdem() { return "REF:" + opId; }
    }

    enum Kind { CREDITED, ALREADY, REJECT, REVIEW }

    record Applied(Kind kind, long bankTotal, String reason) {
        static Applied credited(long total) { return new Applied(Kind.CREDITED, total, ""); }
        static Applied already(long total) { return new Applied(Kind.ALREADY, total, ""); }
        static Applied reject(String reason) { return new Applied(Kind.REJECT, 0L, reason); }
        static Applied review(String reason) { return new Applied(Kind.REVIEW, 0L, reason); }
    }

    enum RefundResult { REFUNDED, REVIEW, PENDING }

    private enum Plan { PAY, DONE, REVIEW }

    final Database db;
    final Daos daos;
    final EconomyPort econ;
    final SyncService sync;
    final AuditLog audit;
    final ConcurrentHashMap<String, Op> inflight = new ConcurrentHashMap<>();
    /** Set by the creation service: resumes a CREATE whose debit is confirmed (complete or refund). */
    volatile Function<Op, CompletableFuture<?>> createResumer = op -> CompletableFuture.completedFuture(null);

    PendingOps(Database db, Daos daos, EconomyPort econ, SyncService sync, AuditLog audit) {
        this.db = db;
        this.daos = daos;
        this.econ = econ;
        this.sync = sync;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ small utilities

    static Throwable unwrap(Throwable t) {
        Throwable c = t;
        while (c instanceof CompletionException && c.getCause() != null) c = c.getCause();
        return c;
    }

    /** Connection loss, timeout, deadlock exhaustion: worth retrying; the money state is still recoverable. */
    static boolean isTransient(Throwable t) {
        for (Throwable c = unwrap(t); c != null; c = c.getCause()) {
            if (c instanceof SQLTransientException || Database.isUnavailable(c)) return true;
            if (c.getCause() == c) break;
        }
        return false;
    }

    static <T> CompletableFuture<T> done(T v) { return CompletableFuture.completedFuture(v); }

    static CompletableFuture<Void> delay(long seconds) {
        return CompletableFuture.runAsync(() -> { }, CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS));
    }

    static <T> CompletableFuture<T> flat(CompletableFuture<CompletableFuture<T>> f) { return f.thenCompose(x -> x); }

    static void auditTx(AuditLog audit, Tx tx, ActorKind kind, UUID actor, long clanId, String action, JsonObject detail)
            throws SQLException {
        audit.appendInTx(tx, kind, actor == null ? SYSTEM : actor, clanId, action, detail == null ? "{}" : detail.toString());
    }

    CompletableFuture<Void> refreshClan(long clanId) {
        return sync.refreshClans(List.of(clanId)).handle((v, e) -> {
            if (e != null) ClansMod.LOGGER.warn("[RiskersClans] refresh del clan {} fallo: {}", clanId, e.toString());
            return null;
        });
    }

    /** Economy call with a hard timeout. Any exception or timeout is AMBIGUOUS: money may have moved. */
    CompletableFuture<EconomyResult> econCall(Supplier<CompletableFuture<EconomyResult>> call) {
        CompletableFuture<EconomyResult> f;
        try {
            f = call.get();
        } catch (Throwable t) {
            f = CompletableFuture.failedFuture(t);
        }
        return f.orTimeout(ECONOMY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .handle((r, e) -> e == null && r != null ? r : new EconomyResult(EconomyResult.Status.AMBIGUOUS, -1L, -1L));
    }

    CompletableFuture<EconomyResult> withdraw(UUID player, long amount) { return econCall(() -> econ.withdraw(player, amount)); }

    CompletableFuture<EconomyResult> payBack(UUID player, long amount) { return econCall(() -> econ.deposit(player, amount)); }

    /** Best-effort: persists step=1 ("the withdraw happened") so a crash after this point can be recovered. */
    CompletableFuture<Void> markWithdrawn(Op op) {
        op.stage = 1;
        return db.tx(tx -> daos.ledger().setStep(tx, op.opId, 1)).handle((ok, e) -> {
            if (e != null) ClansMod.LOGGER.warn("[RiskersClans] step=1 de {} no se pudo guardar (queda en memoria): {}", op.opId, e.toString());
            return null;
        });
    }

    // ------------------------------------------------------------------ pre-debit endings

    /** Definite failure of the withdraw: nothing moved. */
    CompletableFuture<Void> abort(Op op, String flag) {
        op.stage = 4;
        inflight.remove(op.opId);
        return db.tx(tx -> {
            daos.ledger().transition(tx, op.opId, LedgerState.PENDING, LedgerState.ABORTED, flag);
            if (op.kind == LedgerKind.CREATE) daos.reservations().release(tx, op.clanId);
            return null;
        }).handle((v, e) -> {
            if (e != null) ClansMod.LOGGER.warn("[RiskersClans] abort de {} fallo (lo recoge la recuperacion): {}", op.opId, e.toString());
            return null;
        });
    }

    /** Ambiguous withdraw or an unknown PENDING row: park it for staff, with the player's balance in the audit trail. */
    CompletableFuture<Void> review(Op op, String flag, boolean keepReservation) {
        op.stage = 4;
        inflight.remove(op.opId);
        ClansMod.LOGGER.error("[RiskersClans] NEEDS_REVIEW {} ({} {} de {}): {}", op.opId, op.kind, op.amount, op.uuid, flag);
        CompletableFuture<Void> mark = db.tx(tx -> {
            daos.ledger().transition(tx, op.opId, LedgerState.PENDING, LedgerState.NEEDS_REVIEW, flag);
            if (op.kind == LedgerKind.CREATE && !keepReservation) daos.reservations().release(tx, op.clanId);
            JsonObject d = new JsonObject();
            d.addProperty("op", op.opId);
            d.addProperty("flag", flag);
            d.addProperty("amount", op.amount);
            auditTx(audit, tx, ActorKind.SYSTEM, op.uuid, op.clanId, "LEDGER_NEEDS_REVIEW", d);
            return null;
        }).handle((v, e) -> {
            if (e != null) ClansMod.LOGGER.error("[RiskersClans] no pude marcar {} NEEDS_REVIEW: {}", op.opId, e.toString());
            return null;
        });
        if (!econ.available()) return mark;
        return mark.thenCompose(v -> econ.balance(op.uuid).handle((b, e) -> b == null || e != null ? -1L : b))
                .thenCompose(bal -> {
                    JsonObject d = new JsonObject();
                    d.addProperty("op", op.opId);
                    d.addProperty("balanceNow", bal);
                    return audit.append(ActorKind.SYSTEM, op.uuid, op.clanId, "LEDGER_REVIEW_BALANCE", d.toString())
                            .handle((x, e) -> (Void) null);
                });
    }

    // ------------------------------------------------------------------ deposit credit

    /** One credit transaction (design 6.5 step 3). Idempotent: an APPLIED row is reported, never credited twice. */
    CompletableFuture<Applied> creditDeposit(Op op, String flag) {
        return db.tx(tx -> applyDeposit(tx, op, flag));
    }

    private Applied applyDeposit(Tx tx, Op op, String flag) throws SQLException {
        Optional<LedgerEntry> le = daos.ledger().byOpId(tx, op.opId);
        if (le.isEmpty()) return Applied.review("ledger_missing");
        LedgerEntry e = le.get();
        if (e.state() == LedgerState.APPLIED) {
            return Applied.already(daos.clans().byId(tx, op.clanId).map(ClanRow::bankTotal).orElse(0L));
        }
        if (e.state() != LedgerState.PENDING) return Applied.review("state_" + e.state());
        Optional<ClanRow> lc = daos.clans().lockById(tx, op.clanId);
        if (lc.isEmpty() || lc.get().state() == ClanState.DISBANDED) return Applied.reject("clan_gone");
        Optional<MemberRow> m = daos.members().byUuid(tx, op.uuid);
        if (m.isEmpty() || m.get().clanId() != op.clanId) return Applied.reject("not_member");
        if (!daos.ledger().transition(tx, op.opId, LedgerState.PENDING, LedgerState.APPLIED, flag)) {
            return Applied.review("transition_lost");
        }
        ClanRow c = lc.get();
        ClanRow after = ClanRowEdit.of(c).bankDep(c.bankDep() + op.amount).build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.BANK);
        JsonObject d = new JsonObject();
        d.addProperty("op", op.opId);
        d.addProperty("amount", op.amount);
        d.addProperty("bankTotalAfter", after.bankTotal());
        if (!flag.isEmpty()) d.addProperty("flag", flag);
        auditTx(audit, tx, ActorKind.PLAYER, op.uuid, op.clanId, "BANK_DEPOSIT", d);
        return Applied.credited(after.bankTotal());
    }

    /** Result of a deposit after the credit tx answered (shared by the live flow and by recovery). */
    CompletableFuture<Result<DepositReceipt>> settleDeposit(Op op, Applied a) {
        switch (a.kind()) {
            case CREDITED:
            case ALREADY:
                op.stage = 4;
                inflight.remove(op.opId);
                return refreshClan(op.clanId)
                        .thenApply(v -> Result.ok(new DepositReceipt(op.opId, op.amount, a.bankTotal(), false)));
            case REJECT:
                return refund(op, a.reason()).thenApply(r -> refundToResult(op, r));
            case REVIEW:
            default:
                op.stage = 4;
                inflight.remove(op.opId);
                return done(Result.err(ErrorCode.INTERNAL, "review:" + a.reason()));
        }
    }

    static Result<DepositReceipt> refundToResult(Op op, RefundResult r) {
        switch (r) {
            case REFUNDED: return Result.ok(new DepositReceipt(op.opId, op.amount, 0L, true));
            case PENDING: return Result.err(ErrorCode.MAINTENANCE, "refund_pending");
            case REVIEW:
            default: return Result.err(ErrorCode.INTERNAL, "review:refund");
        }
    }

    /** Credit with in-line retries on transient DB errors; after that the op stays in memory/ledger for the 60 s recovery task. */
    CompletableFuture<Result<DepositReceipt>> creditWithRetry(Op op, String flag, int attempt) {
        return flat(creditDeposit(op, flag).<CompletableFuture<Result<DepositReceipt>>>handle((a, ex) -> {
            if (ex == null) return settleDeposit(op, a);
            if (isTransient(ex)) {
                if (attempt < CREDIT_RETRIES) return delay(RETRY_DELAY_SECONDS).thenCompose(x -> creditWithRetry(op, flag, attempt + 1));
                ClansMod.LOGGER.warn("[RiskersClans] credito de {} pendiente de recuperacion: {}", op.opId, ex.toString());
                return done(Result.<DepositReceipt>err(ErrorCode.MAINTENANCE, "pending_recovery"));
            }
            ClansMod.LOGGER.error("[RiskersClans] credito de {} fallo de forma no transitoria, reembolso: {}", op.opId, ex.toString());
            return refund(op, "credit_error").thenApply(r -> refundToResult(op, r));
        }));
    }

    // ------------------------------------------------------------------ refund (compensation)

    /**
     * Automatic compensation after a confirmed debit (design 6.5 step 4): writes a REFUND row (idem REF:{op}) and the original ABORTED in
     * one transaction, pays the player back through Impactor, then settles the REFUND row. Only a failed or ambiguous refund ends in
     * NEEDS_REVIEW. A DB failure leaves the op at stage 1 and reports PENDING (the recovery task retries).
     */
    CompletableFuture<RefundResult> refund(Op op, String reason) {
        op.refunding = true;
        return flat(db.tx(tx -> planRefund(tx, op, reason)).<CompletableFuture<RefundResult>>handle((plan, ex) -> {
            if (ex != null) {
                ClansMod.LOGGER.warn("[RiskersClans] REFUND de {} pendiente (BD): {}", op.opId, ex.toString());
                return done(RefundResult.PENDING);
            }
            switch (plan) {
                case DONE:
                    op.stage = 4;
                    inflight.remove(op.opId);
                    return refreshClan(op.clanId).thenApply(v -> RefundResult.REFUNDED);
                case PAY:
                    return payRefund(op, 1);
                case REVIEW:
                default:
                    return reviewRefund(op, "REFUND_STATE").thenApply(v -> RefundResult.REVIEW);
            }
        }));
    }

    private Plan planRefund(Tx tx, Op op, String reason) throws SQLException {
        Optional<LedgerEntry> existing = daos.ledger().byOpId(tx, op.refundOpId());
        if (existing.isPresent()) {
            LedgerState s = existing.get().state();
            if (s == LedgerState.APPLIED) return Plan.DONE;
            if (s == LedgerState.PENDING && op.stage <= 1) return Plan.PAY;   // deposit not issued yet: safe to continue
            return Plan.REVIEW;
        }
        Optional<LedgerEntry> orig = daos.ledger().byOpId(tx, op.opId);
        if (orig.isPresent()) {
            LedgerState os = orig.get().state();
            if (os == LedgerState.NEEDS_REVIEW) return Plan.REVIEW;
            if (os == LedgerState.PENDING) {
                String flag = "REFUND:" + reason;
                daos.ledger().transition(tx, op.opId, LedgerState.PENDING, LedgerState.ABORTED, flag.length() > 32 ? flag.substring(0, 32) : flag);
            }
        }
        if (op.amount <= 0) {
            // Zero-cost op: nothing was debited, so there is nothing to give back (no REFUND row, no economy call).
            if (op.kind == LedgerKind.CREATE) daos.reservations().release(tx, op.clanId);
            return Plan.DONE;
        }
        LedgerEntry ref = new LedgerEntry(0L, op.refundOpId(), op.refundIdem(), op.clanId, op.uuid, LedgerKind.REFUND, op.amount,
                LedgerState.PENDING, 0, "", 0, 0, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, ref)) return Plan.REVIEW;
        if (op.kind == LedgerKind.CREATE) daos.reservations().release(tx, op.clanId);
        JsonObject d = new JsonObject();
        d.addProperty("op", op.opId);
        d.addProperty("amount", op.amount);
        d.addProperty("reason", reason);
        auditTx(audit, tx, ActorKind.SYSTEM, op.uuid, op.clanId, "LEDGER_REFUND_STARTED", d);
        return Plan.PAY;
    }

    private CompletableFuture<RefundResult> payRefund(Op op, int attempt) {
        if (!econ.available()) {
            // Cannot pay now (peer vanished): leave the REFUND row PENDING at stage 1; recovery retries when the peer is back.
            op.stage = 1;
            return done(RefundResult.PENDING);
        }
        op.stage = 2;
        return payBack(op.uuid, op.amount).thenCompose(r -> {
            switch (r.status()) {
                case SUCCESS:
                    op.stage = 3;
                    return finishRefund(op);
                case FAILED:
                    if (attempt < REFUND_ATTEMPTS) {
                        op.stage = 1;   // definite failure: nothing moved, safe to try again
                        return delay(RETRY_DELAY_SECONDS).thenCompose(x -> payRefund(op, attempt + 1));
                    }
                    return reviewRefund(op, "REFUND_FAILED").thenApply(v -> RefundResult.REVIEW);
                case AMBIGUOUS:
                default:
                    return reviewRefund(op, "REFUND_AMBIGUOUS").thenApply(v -> RefundResult.REVIEW);
            }
        });
    }

    private CompletableFuture<RefundResult> finishRefund(Op op) {
        return db.tx(tx -> {
            daos.ledger().transition(tx, op.refundOpId(), LedgerState.PENDING, LedgerState.APPLIED, "");
            JsonObject d = new JsonObject();
            d.addProperty("op", op.opId);
            d.addProperty("amount", op.amount);
            auditTx(audit, tx, ActorKind.SYSTEM, op.uuid, op.clanId, "LEDGER_REFUNDED", d);
            return null;
        }).handle((v, e) -> {
            if (e != null) {
                // The player HAS been paid; only the bookkeeping is late. Stage 3 makes recovery finish it.
                ClansMod.LOGGER.warn("[RiskersClans] REFUND {} pagado, falta cerrar el ledger: {}", op.opId, e.toString());
                return RefundResult.REFUNDED;
            }
            op.stage = 4;
            inflight.remove(op.opId);
            return RefundResult.REFUNDED;
        }).thenCompose(r -> refreshClan(op.clanId).thenApply(x -> r));
    }

    private CompletableFuture<Void> reviewRefund(Op op, String flag) {
        op.stage = 4;
        inflight.remove(op.opId);
        ClansMod.LOGGER.error("[RiskersClans] REFUND de {} ({} a {}) a NEEDS_REVIEW: {}", op.opId, op.amount, op.uuid, flag);
        return db.tx(tx -> {
            daos.ledger().transition(tx, op.refundOpId(), LedgerState.PENDING, LedgerState.NEEDS_REVIEW, flag);
            JsonObject d = new JsonObject();
            d.addProperty("op", op.opId);
            d.addProperty("flag", flag);
            auditTx(audit, tx, ActorKind.SYSTEM, op.uuid, op.clanId, "LEDGER_REFUND_REVIEW", d);
            return null;
        }).handle((v, e) -> {
            if (e != null) ClansMod.LOGGER.error("[RiskersClans] no pude marcar REFUND de {} NEEDS_REVIEW: {}", op.opId, e.toString());
            return null;
        });
    }

    // ------------------------------------------------------------------ recovery (every 60 s and at boot)

    /** @return number of PENDING rows of this node that were reconciled. Never blocks; all work is future continuations. */
    CompletableFuture<Integer> recover() {
        long cutoff = db.clock().nowSeconds() - RECOVER_AGE_SECONDS;
        long aliveSince = db.clock().nowSeconds() - ORPHAN_SILENCE_SECONDS;
        boolean canAdopt = econ.available();
        return db.tx(tx -> {
            List<LedgerEntry> mine = new ArrayList<>(daos.ledger().pendingForNode(tx, db.nodeId(), cutoff));
            // Rows of a node that crashed and never came back (or was renamed/retired): claim them atomically, so exactly one node settles each.
            if (canAdopt) {
                for (LedgerEntry o : daos.ledger().pendingOrphans(tx, db.nodeId(), cutoff, aliveSince)) {
                    if (daos.ledger().adopt(tx, o.opId(), o.node(), db.nodeId())) {
                        ClansMod.LOGGER.warn("[RiskersClans] adopto {} del nodo caido {}", o.opId(), o.node());
                        mine.add(o);
                    }
                }
            }
            return mine;
        }).thenCompose(list -> {
            CompletableFuture<Integer> acc = done(0);
            for (LedgerEntry e : new ArrayList<>(list)) {
                acc = acc.thenCompose(n -> reconcile(e).handle((ok, ex) -> {
                    if (ex != null) ClansMod.LOGGER.warn("[RiskersClans] recuperacion de {} fallo: {}", e.opId(), ex.toString());
                    return ok != null && ok ? n + 1 : n;
                }));
            }
            return acc;
        });
    }

    private CompletableFuture<Boolean> reconcile(LedgerEntry e) {
        // A REFUND row is tracked in memory under its ORIGINAL op id ("REF-" + opId).
        String key = e.kind() == LedgerKind.REFUND && e.opId().startsWith("REF-") ? e.opId().substring(4) : e.opId();
        Op op = inflight.get(key);
        if (op != null) {
            if (!op.busy.compareAndSet(false, true)) return done(false);
            return resume(op).handle((v, ex) -> {
                op.busy.set(false);
                if (ex != null) ClansMod.LOGGER.warn("[RiskersClans] recuperacion de {} fallo: {}", op.opId, ex.toString());
                return ex == null;
            });
        }
        // Unknown to this boot (crash or restart): decide from the ledger alone.
        switch (e.kind()) {
            case DEPOSIT:
                if (e.step() >= 1) {
                    Op adopted = adopt(e);
                    if (adopted == null) return done(false);
                    return resume(adopted).handle((v, ex) -> { adopted.busy.set(false); return ex == null; });
                }
                return parkUnknown(e, "UNKNOWN_AFTER_CRASH");
            case CREATE:
                if (e.step() >= 1) {
                    Op adopted = adopt(e);
                    if (adopted == null) return done(false);
                    // The spec of the clan died with the process: give the money back (name/tag reservation is released by the refund).
                    return refund(adopted, "lost_after_crash").handle((r, ex) -> { adopted.busy.set(false); return ex == null; });
                }
                return parkUnknown(e, "UNKNOWN_AFTER_CRASH");
            case REFUND:
                return db.tx(tx -> daos.ledger().transition(tx, e.opId(), LedgerState.PENDING, LedgerState.NEEDS_REVIEW, "REFUND_UNKNOWN"))
                        .handle((ok, ex) -> ex == null && Boolean.TRUE.equals(ok));
            default:
                return done(false);
        }
    }

    private Op adopt(LedgerEntry e) {
        Op o = new Op(e.opId(), e.kind(), e.uuid(), e.clanId(), e.amount());
        o.stage = 1;
        return inflight.putIfAbsent(e.opId(), o) == null ? o : null;
    }

    private CompletableFuture<Boolean> parkUnknown(LedgerEntry e, String flag) {
        Op o = new Op(e.opId(), e.kind(), e.uuid(), e.clanId(), e.amount());
        if (inflight.putIfAbsent(e.opId(), o) != null) return done(false);
        return review(o, flag, true).handle((v, ex) -> true);
    }

    /** Continues an in-memory op from its stage. The caller holds the busy flag. */
    private CompletableFuture<?> resume(Op op) {
        if (op.refunding && op.stage <= 1) return refund(op, "recovery");
        switch (op.stage) {
            case 1:
                if (op.kind == LedgerKind.DEPOSIT) {
                    return creditDeposit(op, "RECOVERED").thenCompose(a -> settleDeposit(op, a));
                }
                if (op.kind == LedgerKind.CREATE) {
                    if (op.create == null) return refund(op, "lost_create_data");
                    return createResumer.apply(op);
                }
                return refund(op, "unsupported_kind");
            case 3:
                return finishRefund(op);
            case 2:
                return reviewRefund(op, "REFUND_UNKNOWN");
            default:
                return done(null);   // stage 0: the economy call is still in flight (it times out by itself); stage 4: finished
        }
    }
}
