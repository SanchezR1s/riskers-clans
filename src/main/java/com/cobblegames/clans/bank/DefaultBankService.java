package com.cobblegames.clans.bank;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.peer.EconomyResult;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tax.ClanRowEdit;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;

/**
 * Bank flows (design 6.5, 6.7). Economy is touched only by deposit (and clan creation); purchases are pure bank arithmetic inside the
 * caller's transaction. All JDBC runs on the DB thread, Impactor on the economy thread, results return as futures: nothing here
 * waits, and nothing runs per tick.
 */
public final class DefaultBankService implements BankService {
    private static final UUID SYSTEM = PendingOps.SYSTEM;

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final SnapshotHolder snapshot;
    private final SyncService sync;
    private final AuditLog audit;
    private final EconomyPort econ;
    private final PendingOps ops;
    /** Per-node anti-spam: one deposit in progress per player, and a cooldown between deposits (nanoTime, never the wall clock). */
    private final Set<UUID> depositing = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> lastDepositNanos = new ConcurrentHashMap<>();

    DefaultBankService(Database db, Daos daos, SettingsHolder settings, ConfigManager config, SnapshotHolder snapshot,
                              SyncService sync, AuditLog audit, EconomyPort econ, PendingOps ops) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.config = config;
        this.snapshot = snapshot;
        this.sync = sync;
        this.audit = audit;
        this.econ = econ;
        this.ops = ops;
    }

    // ------------------------------------------------------------------ deposit

    @Override
    public CompletableFuture<Result<DepositReceipt>> deposit(Actor a, long amount) {
        ClansConfig cfg = config.current();
        ClanSettings s = settings.get();
        if (cfg.readOnly || !cfg.nodeMode.allowsWrites) return PendingOps.done(Result.err(ErrorCode.NODE_READ_ONLY));
        if (!cfg.economyActive() || !econ.available()) return PendingOps.done(Result.err(ErrorCode.ECONOMY_UNAVAILABLE));
        if (s.frozenAll()) return PendingOps.done(Result.err(ErrorCode.MAINTENANCE));
        long min = s.num(SettingKeys.DEPOSIT_MIN);
        long max = s.num(SettingKeys.DEPOSIT_MAX);
        if (amount <= 0 || amount < min || (max > 0 && amount > max)) {
            return PendingOps.done(Result.err(ErrorCode.LIMIT_REACHED, "min:" + min + ",max:" + max));
        }
        // One deposit per player at a time, plus a short cooldown. Both are plain map operations: no blocking, no IO.
        long nowN = System.nanoTime();
        long cooldownN = Math.max(0L, s.num(SettingKeys.DEPOSIT_COOLDOWN_S)) * 1_000_000_000L;
        Long last = lastDepositNanos.get(a.uuid());
        if (last != null && nowN - last < cooldownN) return PendingOps.done(Result.err(ErrorCode.COOLDOWN));
        if (!depositing.add(a.uuid())) return PendingOps.done(Result.err(ErrorCode.COOLDOWN, "busy"));

        final ZoneId zone = zone(cfg);
        CompletableFuture<Result<DepositReceipt>> run = PendingOps.flat(
                db.tx(tx -> prepareDeposit(tx, a, amount, s, zone)).<CompletableFuture<Result<DepositReceipt>>>handle((prep, ex) -> {
                    if (ex != null) return PendingOps.done(failure(ex));
                    if (prep instanceof Result.Err<PendingOps.Op> err) return PendingOps.done(Result.err(err.code(), err.detail()));
                    PendingOps.Op op = ((Result.Ok<PendingOps.Op>) prep).value();
                    ops.inflight.put(op.opId, op);
                    return runDeposit(op).whenComplete((r, e2) -> op.busy.set(false));
                }));
        return run.whenComplete((r, e) -> {
            lastDepositNanos.put(a.uuid(), System.nanoTime());
            depositing.remove(a.uuid());
        });
    }

    /** Step 1 (design 6.5): checks + PENDING row in ONE transaction. A DB outage rejects the deposit before any money moves. */
    private Result<PendingOps.Op> prepareDeposit(Tx tx, Actor a, long amount, ClanSettings s, ZoneId zone) throws SQLException {
        Optional<MemberRow> m = daos.members().byUuid(tx, a.uuid());
        if (m.isEmpty()) return Result.err(ErrorCode.NOT_IN_CLAN);
        Optional<ClanRow> lc = daos.clans().lockById(tx, m.get().clanId());
        if (lc.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        if (lc.get().state() == ClanState.DISBANDED) return Result.err(ErrorCode.STATE_FORBIDS, "disbanded");
        long dailyMax = s.num(SettingKeys.DEPOSIT_DAILY_MAX);
        if (dailyMax > 0) {
            long used = daos.ledger().depositedSince(tx, a.uuid(), BankMath.dayStart(tx.now(), zone));
            if (used + amount > dailyMax) return Result.err(ErrorCode.LIMIT_REACHED, "daily_remaining:" + Math.max(0L, dailyMax - used));
        }
        String opId = "dep-" + UUID.randomUUID();
        LedgerEntry e = new LedgerEntry(0L, opId, "DEP:" + opId, lc.get().id(), a.uuid(), LedgerKind.DEPOSIT, amount,
                LedgerState.PENDING, 0, "", 0, 0, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.INTERNAL, "ledger_duplicate");
        return Result.ok(new PendingOps.Op(opId, LedgerKind.DEPOSIT, a.uuid(), lc.get().id(), amount));
    }

    /** Steps 2-4: withdraw on the economy thread, record it, credit (or compensate). */
    private CompletableFuture<Result<DepositReceipt>> runDeposit(PendingOps.Op op) {
        return ops.withdraw(op.uuid, op.amount).thenCompose(r -> {
            switch (r.status()) {
                case FAILED:
                    return ops.abort(op, "WITHDRAW_FAILED")
                            .thenApply(v -> Result.<DepositReceipt>err(ErrorCode.INSUFFICIENT_FUNDS));
                case AMBIGUOUS:
                    return ops.review(op, "AMBIGUOUS_WITHDRAW", false)
                            .thenApply(v -> Result.<DepositReceipt>err(ErrorCode.TIMEOUT, "review"));
                case SUCCESS:
                default:
                    String flag = BankMath.deltaMatches(r.balanceBefore(), r.balanceAfter(), op.amount) ? "" : "DELTA_MISMATCH";
                    if (!flag.isEmpty()) {
                        ClansMod.LOGGER.warn("[RiskersClans] deposito {}: saldo {} -> {} no coincide con {}", op.opId,
                                r.balanceBefore(), r.balanceAfter(), op.amount);
                    }
                    return ops.markWithdrawn(op).thenCompose(v -> ops.creditWithRetry(op, flag, 0));
            }
        });
    }

    // ------------------------------------------------------------------ level up

    @Override
    public CompletableFuture<Result<ClanView>> buyLevel(Actor a) {
        ClansConfig cfg = config.current();
        if (cfg.readOnly || !cfg.nodeMode.allowsWrites) return PendingOps.done(Result.err(ErrorCode.NODE_READ_ONLY));
        if (settings.get().frozenAll()) return PendingOps.done(Result.err(ErrorCode.MAINTENANCE));
        return PendingOps.flat(db.tx(tx -> levelUp(tx, a)).<CompletableFuture<Result<ClanView>>>handle((r, ex) -> {
            if (ex != null) return PendingOps.done(failure(ex));
            if (r instanceof Result.Err<Long> err) return PendingOps.done(Result.err(err.code(), err.detail()));
            long clanId = ((Result.Ok<Long>) r).value();
            return sync.refreshClans(List.of(clanId)).handle((v, e) -> {
                if (e != null) ClansMod.LOGGER.warn("[RiskersClans] refresh tras subir nivel fallo: {}", e.toString());
                Optional<ClanView> view = snapshot.get().clan(clanId);
                return view.<Result<ClanView>>map(Result::ok).orElseGet(() -> Result.err(ErrorCode.INTERNAL, "level_up_done"));
            });
        }));
    }

    private Result<Long> levelUp(Tx tx, Actor a) throws SQLException {
        ClanSettings s = settings.get();
        Optional<MemberRow> m = daos.members().byUuid(tx, a.uuid());
        if (m.isEmpty()) return Result.err(ErrorCode.NOT_IN_CLAN);
        if (m.get().role() != ClanRole.LEADER && !a.staff()) return Result.err(ErrorCode.NO_PERMISSION);   // role re-read in the tx
        Optional<ClanRow> lc = daos.clans().lockById(tx, m.get().clanId());
        if (lc.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = lc.get();
        if (c.state() != ClanState.ACTIVE && c.state() != ClanState.GRACE) return Result.err(ErrorCode.STATE_FORBIDS, c.state().name());
        int target = c.level() + 1;
        if (target > 5) return Result.err(ErrorCode.LIMIT_REACHED, "max_level");
        long needXp = s.levelXp(target);
        if (c.xp() < needXp) return Result.err(ErrorCode.REQUIREMENT_NOT_MET, "xp:" + needXp);
        long cost = s.levelCost(target);
        Result<ClanRow> charged = chargeInTx(tx, c, LedgerKind.LEVELUP, cost, "LVL:" + c.id() + ":" + target);
        if (charged instanceof Result.Err<ClanRow> err) return Result.err(err.code(), err.detail());
        ClanRow paid = ((Result.Ok<ClanRow>) charged).value();
        ClanRow after = ClanRowEdit.of(paid).level(target).build();
        ClanRowEdit.commit(tx, daos.clans(), paid, after, EventKind.CLAN);
        JsonObject d = new JsonObject();
        d.addProperty("level", target);
        d.addProperty("cost", cost);
        PendingOps.auditTx(audit, tx, a.staff() ? ActorKind.ADMIN : ActorKind.PLAYER, a.uuid(), c.id(), "CLAN_LEVEL_UP", d);
        return Result.ok(c.id());
    }

    // ------------------------------------------------------------------ shared purchase primitive

    @Override
    public Result<ClanRow> chargeInTx(Tx tx, ClanRow lockedClan, LedgerKind kind, long amount, String idemKey) throws SQLException {
        return charge(tx, daos, settings.get(), lockedClan, kind, amount, idemKey, SYSTEM);
    }

    /**
     * The purchase primitive itself (0.1.8: static so the clan shop shares it and can stamp the buyer on the ledger row; every other caller
     * keeps the SYSTEM actor). The clan row must already be locked by the caller's transaction.
     */
    public static Result<ClanRow> charge(Tx tx, Daos daos, ClanSettings s, ClanRow lockedClan, LedgerKind kind, long amount, String idemKey,
                                         UUID ledgerActor) throws SQLException {
        if (kind != LedgerKind.LEVELUP && kind != LedgerKind.TAGBUY) return Result.err(ErrorCode.INTERNAL, "bad_kind");
        if (amount < 0 || idemKey == null || idemKey.isBlank() || idemKey.length() > 96) return Result.err(ErrorCode.INTERNAL, "bad_args");
        if (lockedClan.state() == ClanState.DISBANDED || lockedClan.state() == ClanState.FROZEN) {
            return Result.err(ErrorCode.STATE_FORBIDS, lockedClan.state().name());
        }
        if (amount == 0) return Result.ok(lockedClan);
        BankMath.Split plan = BankMath.planPurchase(amount, lockedClan.bankDep(), lockedClan.bankPrize(), s.minDepositSharePct());
        if (plan == null) {
            long missing = BankMath.shortfall(amount, lockedClan.bankDep(), lockedClan.bankPrize(), s.minDepositSharePct());
            return Result.err(ErrorCode.INSUFFICIENT_FUNDS, "missing:" + missing + ",depShare:" + s.minDepositSharePct());
        }
        String opId = idemKey.length() <= 64 ? idemKey : idemKey.substring(0, 64);
        LedgerEntry e = new LedgerEntry(0L, opId, idemKey, lockedClan.id(), ledgerActor == null ? SYSTEM : ledgerActor, kind, amount,
                LedgerState.APPLIED, 0, "", 0, 0, tx.node(), tx.now());
        // Same idem_key twice (double click, retry): refuse BEFORE touching the bank, so nothing is charged twice.
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.CONFLICT, "duplicate_charge");
        ClanRow after = ClanRowEdit.of(lockedClan)
                .bankDep(lockedClan.bankDep() - plan.fromDep())
                .bankPrize(lockedClan.bankPrize() - plan.fromPrize())
                .build();
        if (!daos.clans().updateIfVersion(tx, after, lockedClan.version())) return Result.err(ErrorCode.CONFLICT, "version");
        Optional<ClanRow> fresh = daos.clans().byId(tx, lockedClan.id());
        if (fresh.isEmpty()) throw new IllegalStateException("clan vanished inside charge: " + lockedClan.id());
        return Result.ok(fresh.get());
    }

    // ------------------------------------------------------------------ staff adjustment

    @Override
    public CompletableFuture<Result<Ack>> adminAdjust(Actor admin, long clanId, long deltaDep, long deltaPrize, String reason) {
        if (!admin.staff()) return PendingOps.done(Result.err(ErrorCode.NO_PERMISSION));
        if (reason == null || reason.isBlank()) return PendingOps.done(Result.err(ErrorCode.REQUIREMENT_NOT_MET, "reason"));
        if (deltaDep == 0 && deltaPrize == 0) return PendingOps.done(Result.err(ErrorCode.REQUIREMENT_NOT_MET, "empty"));
        final String why = reason.length() > 200 ? reason.substring(0, 200) : reason;
        return PendingOps.flat(db.tx(tx -> adjust(tx, admin, clanId, deltaDep, deltaPrize, why)).<CompletableFuture<Result<Ack>>>handle((r, ex) -> {
            if (ex != null) return PendingOps.done(failure(ex));
            if (r instanceof Result.Err<Long> err) return PendingOps.done(Result.err(err.code(), err.detail()));
            return sync.refreshClans(List.of(clanId)).handle((v, e) -> Result.ok(Ack.OK));
        }));
    }

    private Result<Long> adjust(Tx tx, Actor admin, long clanId, long deltaDep, long deltaPrize, String reason) throws SQLException {
        Optional<ClanRow> lc = daos.clans().lockById(tx, clanId);
        if (lc.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = lc.get();
        long dep = c.bankDep() + deltaDep;
        long prize = c.bankPrize() + deltaPrize;
        if (dep < 0 || prize < 0) return Result.err(ErrorCode.INSUFFICIENT_FUNDS, "negative_balance");
        String opId = "adm-" + UUID.randomUUID();
        LedgerEntry e = new LedgerEntry(0L, opId, "ADM:" + opId, clanId, admin.uuid(), LedgerKind.ADMIN, deltaDep + deltaPrize,
                LedgerState.APPLIED, 0, "ADMIN", 0, 0, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.INTERNAL, "ledger_duplicate");
        ClanRow after = ClanRowEdit.of(c).bankDep(dep).bankPrize(prize).build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.BANK);
        JsonObject d = new JsonObject();
        d.addProperty("op", opId);
        d.addProperty("deltaDep", deltaDep);
        d.addProperty("deltaPrize", deltaPrize);
        d.addProperty("reason", reason);
        PendingOps.auditTx(audit, tx, ActorKind.ADMIN, admin.uuid(), clanId, "BANK_ADJUST", d);
        return Result.ok(clanId);
    }

    // ------------------------------------------------------------------ recovery

    @Override
    public CompletableFuture<Integer> recoverPending() {
        return ops.recover();
    }

    // ------------------------------------------------------------------ helpers

    private static ZoneId zone(ClansConfig cfg) {
        try {
            return ZoneId.of(cfg.timezone);
        } catch (RuntimeException e) {
            return ZoneId.of("America/Santiago");
        }
    }

    static <T> Result<T> failure(Throwable t) {
        Throwable c = PendingOps.unwrap(t);
        if (PendingOps.isTransient(c)) return Result.err(ErrorCode.MAINTENANCE);
        ClansMod.LOGGER.error("[RiskersClans] error de banco: {}", c.toString(), c);
        return Result.err(ErrorCode.INTERNAL);
    }
}
