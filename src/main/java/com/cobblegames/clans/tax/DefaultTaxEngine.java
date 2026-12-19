package com.cobblegames.clans.tax;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.membership.DisbandService;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.week.RankingMath;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.week.CloseStep;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Weekly tax state machine (design 6.9, owner correction 10-24: no accumulated debt).
 * <ul>
 *   <li>{@link #closeWeek} is DB-thread, synchronous, and runs inside the weekly-close transaction of S4: the clan row is locked,
 *       fencing is verified, then EITHER the tax is paid (bank debit + ledger TAX row in the same commit) OR the miss is recorded
 *       (ledger TAX_MISSED row + unpaid_weeks). The ledger insert comes BEFORE any clan mutation, so a duplicate idem_key leaves the
 *       clan untouched (nothing to double-charge) and the outcome is ALREADY_DONE.</li>
 *   <li>{@link #payCurrentWeek} is "Pagar ahora": the leader or an officer pays only the current week and the clan goes back to ACTIVE.</li>
 *   <li>{@link #pauseTax} is the 1-in-12-weeks pause (extension of the interface, see interfaceChangesNeeded).</li>
 * </ul>
 * Week keys: {@code weekT} is the CHARGED week T = W+1 (S4 of the close of week W). Idempotency keys are {@code TAX:{clan}:{T}} and
 * {@code TAXMISS:{clan}:{T}}. The fencing row is the job of the CLOSING week W = previous Monday of T.
 */
public final class DefaultTaxEngine implements TaxEngine {
    /** Job step number of S4 in clan_jobs (S1 = 1 ... S4 = 4). */
    static final int FENCE_STEP = CloseStep.S4_TAX.ordinal() + 1;
    /** All-zero UUID marks system-made ledger/audit rows (the columns are NOT NULL). */
    static final UUID SYSTEM = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final DisbandService disband;
    private final AuditLog audit;
    private final SyncService sync;

    public DefaultTaxEngine(Database db, Daos daos, SettingsHolder settings, ConfigManager config,
                            DisbandService disband, AuditLog audit, SyncService sync) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.config = config;
        this.disband = disband;
        this.audit = audit;
        this.sync = sync;
    }

    // ------------------------------------------------------------------ weekly close (S4)

    @Override
    public TaxOutcome closeWeek(Tx tx, long clanId, int weekT, long ownerEpoch, boolean dryRun) throws SQLException {
        ClanSettings s = settings.get();
        int closingWeek = TaxMath.previousWeek(weekT);
        // Fencing first: an old owner that woke up after a stall must not mutate anything.
        if (!daos.jobs().holdsEpoch(tx, closingWeek, FENCE_STEP, ownerEpoch)) {
            throw new IllegalStateException("tax close fenced off: lease epoch " + ownerEpoch + " no longer holds week " + closingWeek);
        }
        Optional<ClanRow> locked = daos.clans().lockById(tx, clanId);
        if (locked.isEmpty()) return TaxOutcome.SKIPPED_STATE;
        ClanRow c = locked.get();
        if (c.state() == ClanState.DISBANDED) return TaxOutcome.SKIPPED_STATE;
        // frozen_all must never mark the step DONE without charging: fail the step so it is retried after the unfreeze.
        if (s.frozenAll()) throw new IllegalStateException("frozen_all: el cierre de impuestos espera");

        // Already settled for this week (paid earlier, "Pagar ahora", or a previous run of this step).
        if (c.taxPaidWeek() >= weekT || c.lastUnpaidWeek() >= weekT) return TaxOutcome.ALREADY_DONE;

        long now = tx.now();
        if (TaxMath.inHoliday(now, c.taxHolidayUntil())) return TaxOutcome.SKIPPED_HOLIDAY;

        int openingN = daos.weeks().clanWeek(tx, closingWeek, clanId).map(w -> w.memberSnapshotN()).orElse(0);
        int closingN = daos.members().count(tx, clanId);
        long due = TaxMath.amountDue(s, c.level(), openingN, closingN);

        long[] split = TaxMath.splitTax(due, c.bankPrize(), c.bankDep());
        if (split != null) return pay(tx, c, weekT, due, split, openingN, closingN);
        return miss(tx, c, weekT, due, s, openingN, closingN);
    }

    private TaxOutcome pay(Tx tx, ClanRow c, int weekT, long due, long[] split, int openingN, int closingN) throws SQLException {
        String key = "TAX:" + c.id() + ":" + weekT;
        LedgerEntry e = new LedgerEntry(0L, key, key, c.id(), SYSTEM, LedgerKind.TAX, due, LedgerState.APPLIED, 0,
                "", weekT, 0, tx.node(), tx.now());
        // Duplicate idem_key (a second runner or a retry): nothing was mutated yet, so just report it.
        if (!daos.ledger().insert(tx, e)) return TaxOutcome.ALREADY_DONE;

        ClanRow after = ClanRowEdit.of(c)
                .bankPrize(c.bankPrize() - split[0])
                .bankDep(c.bankDep() - split[1])
                .debt(0L)
                .taxPaidWeek(weekT)
                .unpaidWeeks(0)
                .state(ClanState.ACTIVE)
                .frozenAt(0L)
                .build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, c.state() == ClanState.ACTIVE ? EventKind.BANK : EventKind.STATE);
        recordTaxDue(tx, c, weekT, due);

        JsonObject d = new JsonObject();
        d.addProperty("week", weekT);
        d.addProperty("amount", due);
        d.addProperty("fromPrize", split[0]);
        d.addProperty("fromDep", split[1]);
        d.addProperty("openingN", openingN);
        d.addProperty("closingN", closingN);
        d.addProperty("wasState", c.state().name());
        audit.appendInTx(tx, ActorKind.SYSTEM, SYSTEM, c.id(), "TAX_PAID", d.toString());
        return TaxOutcome.PAID;
    }

    private TaxOutcome miss(Tx tx, ClanRow c, int weekT, long due, ClanSettings s, int openingN, int closingN) throws SQLException {
        String key = "TAXMISS:" + c.id() + ":" + weekT;
        LedgerEntry e = new LedgerEntry(0L, key, key, c.id(), SYSTEM, LedgerKind.TAX_MISSED, due, LedgerState.APPLIED, 0,
                "", weekT, 0, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, e)) return TaxOutcome.ALREADY_DONE;

        int unpaid = c.unpaidWeeks() + 1;
        TaxMath.MissTransition t = TaxMath.afterMiss(unpaid, s.autoDisband());
        ClanState next = t.disband() ? ClanState.FROZEN : t.state();   // DISBANDED is applied by DisbandService below
        ClanRow after = ClanRowEdit.of(c)
                .unpaidWeeks(unpaid)
                .lastUnpaidWeek(weekT)
                .debt(0L)
                .state(next)
                .frozenAt(next == ClanState.FROZEN && c.state() != ClanState.FROZEN ? tx.now() : c.frozenAt())
                .build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.STATE);
        recordTaxDue(tx, c, weekT, due);

        JsonObject d = new JsonObject();
        d.addProperty("week", weekT);
        d.addProperty("due", due);
        d.addProperty("bank", c.bankTotal());
        d.addProperty("unpaidWeeks", unpaid);
        d.addProperty("openingN", openingN);
        d.addProperty("closingN", closingN);
        d.addProperty("newState", t.disband() ? ClanState.DISBANDED.name() : next.name());
        audit.appendInTx(tx, ActorKind.SYSTEM, SYSTEM, c.id(), "TAX_MISSED", d.toString());

        if (t.disband()) {
            ClanRow fresh = daos.clans().lockById(tx, c.id()).orElseThrow(() -> new IllegalStateException("clan vanished " + c.id()));
            disband.disbandInTx(tx, fresh, "unpaid");
            audit.appendInTx(tx, ActorKind.SYSTEM, SYSTEM, c.id(), "TAX_AUTO_DISBAND", d.toString());
            return TaxOutcome.DISBANDED;
        }
        if (t.flagStaff()) {
            audit.appendInTx(tx, ActorKind.SYSTEM, SYSTEM, c.id(), "TAX_DISBAND_FLAG", d.toString());
            return TaxOutcome.DISBAND_FLAGGED;
        }
        return TaxOutcome.MISSED;
    }

    /**
     * Writes the bill into clan_week_clan.tax_due of the charged week (the ledger stays the source of truth; this column is the per-week summary
     * the rankings and the result screens read). Creates the week row when the close has not seeded it yet; the S6 seeding step preserves tax_due.
     */
    private void recordTaxDue(Tx tx, ClanRow c, int weekId, long due) throws SQLException {
        Optional<ClanWeekRow> existing = daos.weeks().clanWeek(tx, weekId, c.id());
        ClanWeekRow row = existing
                .map(w -> new ClanWeekRow(w.weekId(), w.clanId(), w.division(), w.memberSnapshotN(), due, w.score(), w.rankPos(), w.rivalId(), w.resultJson()))
                .orElseGet(() -> new ClanWeekRow(weekId, c.id(), RankingMath.effectiveDivision(c.level(), 0), 0, due, 0.0, 0, 0L, "{}"));
        daos.weeks().upsertClanWeek(tx, row);
    }

    // ------------------------------------------------------------------ "Pagar ahora"

    @Override
    public CompletableFuture<Result<Ack>> payCurrentWeek(Actor a) {
        Result<Ack> gate = writeGate();
        if (gate != null) return CompletableFuture.completedFuture(gate);
        final ZoneId zone = zone();
        return db.tx(tx -> payNow(tx, a, zone))
                .thenCompose(r -> refreshOnOk(r))
                .exceptionally(DefaultTaxEngine::failure);
    }

    private Result<Long> payNow(Tx tx, Actor a, ZoneId zone) throws SQLException {
        ClanSettings s = settings.get();
        Optional<MemberRow> m = daos.members().byUuid(tx, a.uuid());
        if (m.isEmpty()) return Result.err(ErrorCode.NOT_IN_CLAN);
        // Role is re-read inside the transaction (design 8.2): a just-demoted officer cannot act on a stale cache.
        if (m.get().role() != ClanRole.LEADER && m.get().role() != ClanRole.OFFICER && !a.staff()) {
            return Result.err(ErrorCode.NO_PERMISSION);
        }
        Optional<ClanRow> locked = daos.clans().lockById(tx, m.get().clanId());
        if (locked.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = locked.get();
        if (c.state() == ClanState.DISBANDED) return Result.err(ErrorCode.STATE_FORBIDS, "disbanded");
        if (c.state() == ClanState.ACTIVE) return Result.err(ErrorCode.STATE_FORBIDS, "nothing_due");

        long now = tx.now();
        int current = TaxMath.weekIdOf(now, zone);
        if (c.taxPaidWeek() >= current) return Result.err(ErrorCode.STATE_FORBIDS, "already_paid");

        int openingN = daos.weeks().clanWeek(tx, current, c.id()).map(w -> w.memberSnapshotN()).orElse(0);
        int closingN = daos.members().count(tx, c.id());
        long due = TaxMath.amountDue(s, c.level(), openingN, closingN);
        long[] split = TaxMath.splitTax(due, c.bankPrize(), c.bankDep());
        if (split == null) return Result.err(ErrorCode.INSUFFICIENT_FUNDS, "missing:" + (due - c.bankTotal()));

        String key = "TAX:" + c.id() + ":" + current;
        LedgerEntry e = new LedgerEntry(0L, key, key, c.id(), a.uuid(), LedgerKind.TAX, due, LedgerState.APPLIED, 0,
                "PAY_NOW", current, 0, tx.node(), now);
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.STATE_FORBIDS, "already_paid");

        ClanRow after = ClanRowEdit.of(c)
                .bankPrize(c.bankPrize() - split[0])
                .bankDep(c.bankDep() - split[1])
                .debt(0L)
                .taxPaidWeek(current)
                .unpaidWeeks(0)
                .state(ClanState.ACTIVE)
                .frozenAt(0L)
                .build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.STATE);
        recordTaxDue(tx, c, current, due);

        JsonObject d = new JsonObject();
        d.addProperty("week", current);
        d.addProperty("amount", due);
        d.addProperty("fromPrize", split[0]);
        d.addProperty("fromDep", split[1]);
        d.addProperty("wasState", c.state().name());
        audit.appendInTx(tx, a.staff() ? ActorKind.ADMIN : ActorKind.PLAYER, a.uuid(), c.id(), "TAX_PAY_NOW", d.toString());
        return Result.ok(c.id());
    }

    // ------------------------------------------------------------------ tax pause (1 per 12 weeks)

    /**
     * Leader-only "vacaciones": skips exactly the next weekly close, once every 12 weeks, only in ACTIVE or GRACE.
     * Not part of {@link TaxEngine} yet; the command module needs it added to the interface.
     */
    public CompletableFuture<Result<Ack>> pauseTax(Actor a) {
        Result<Ack> gate = writeGate();
        if (gate != null) return CompletableFuture.completedFuture(gate);
        return db.tx(tx -> pause(tx, a))
                .thenCompose(r -> refreshOnOk(r))
                .exceptionally(DefaultTaxEngine::failure);
    }

    private Result<Long> pause(Tx tx, Actor a) throws SQLException {
        Optional<MemberRow> m = daos.members().byUuid(tx, a.uuid());
        if (m.isEmpty()) return Result.err(ErrorCode.NOT_IN_CLAN);
        if (m.get().role() != ClanRole.LEADER && !a.staff()) return Result.err(ErrorCode.NO_PERMISSION);
        Optional<ClanRow> locked = daos.clans().lockById(tx, m.get().clanId());
        if (locked.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = locked.get();
        if (c.state() != ClanState.ACTIVE && c.state() != ClanState.GRACE) return Result.err(ErrorCode.STATE_FORBIDS, "state");
        long now = tx.now();
        if (TaxMath.inHoliday(now, c.taxHolidayUntil())) return Result.err(ErrorCode.STATE_FORBIDS, "already_exempt");
        if (!TaxMath.pauseAvailable(now, c.taxPauseUsedAt())) {
            return Result.err(ErrorCode.COOLDOWN, String.valueOf(c.taxPauseUsedAt() + com.cobblegames.clans.config.LiveRules.get().taxPauseCooldownS()));
        }
        ClanRow after = ClanRowEdit.of(c)
                .taxHolidayUntil(TaxMath.pauseUntil(now, c.taxHolidayUntil(), new com.cobblegames.clans.week.WeekCalendar(zone())))
                .taxPauseUsedAt(now)
                .build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.BANK);
        JsonObject d = new JsonObject();
        d.addProperty("until", after.taxHolidayUntil());
        audit.appendInTx(tx, a.staff() ? ActorKind.ADMIN : ActorKind.PLAYER, a.uuid(), c.id(), "TAX_PAUSE", d.toString());
        return Result.ok(c.id());
    }

    // ------------------------------------------------------------------ projection

    @Override
    public long projected(ClanRow clan, int currentMembers, ClanSettings s) {
        return TaxMath.amountDue(s, clan.level(), currentMembers, currentMembers);
    }

    // ------------------------------------------------------------------ helpers

    private ZoneId zone() {
        try {
            return ZoneId.of(config.current().timezone);
        } catch (RuntimeException e) {
            return ZoneId.of("America/Santiago");
        }
    }

    /** Null when writes are allowed on this node right now. */
    private Result<Ack> writeGate() {
        ClansConfig cfg = config.current();
        if (cfg.readOnly || !cfg.nodeMode.allowsWrites) return Result.err(ErrorCode.NODE_READ_ONLY);
        if (settings.get().frozenAll()) return Result.err(ErrorCode.MAINTENANCE);
        return null;
    }

    /** After a successful commit: read-your-write on this node, then map to Ack. A failed refresh never fails the (committed) action. */
    private CompletableFuture<Result<Ack>> refreshOnOk(Result<Long> r) {
        if (r instanceof Result.Ok<Long> ok) {
            return sync.refreshClans(List.of(ok.value()))
                    .handle((v, e) -> {
                        if (e != null) ClansMod.LOGGER.warn("[RiskersClans] refresh tras impuesto fallo: {}", e.toString());
                        return Result.ok(Ack.OK);
                    });
        }
        Result.Err<Long> err = (Result.Err<Long>) r;
        return CompletableFuture.completedFuture(Result.err(err.code(), err.detail()));
    }

    static <T> Result<T> failure(Throwable t) {
        Throwable c = t;
        while ((c instanceof CompletionException) && c.getCause() != null) c = c.getCause();
        if (Database.isUnavailable(c) || c instanceof java.sql.SQLTransientException) return Result.err(ErrorCode.MAINTENANCE);
        ClansMod.LOGGER.error("[RiskersClans] error de impuesto: {}", c.toString(), c);
        return Result.err(ErrorCode.INTERNAL);
    }

    /** Settings key used for the founding season length; exposed for the creation service. */
    static long founderWeeks(ClanSettings s) { return s.num(SettingKeys.FOUNDER_WEEKS); }
}
