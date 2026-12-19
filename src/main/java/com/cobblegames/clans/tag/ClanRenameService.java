package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.sync.SyncService;
import com.google.gson.JsonObject;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * /clan renombrar (0.1.3, design 7: 50.000 from the bank, 30-day cooldown). NO migration: the charge is a TAGBUY ledger row with idem key
 * "REN:..." and the cooldown is read from the last {@code clan_rename} audit row (audit retention is at least 30 days). A schema bump would
 * have turned every older node read-only (design 10.3). Name rules = clan creation ({@link TagLists#clanName}). Leader only.
 * {@code confirmed=false} runs every check in a read-only pass and answers NEEDS_CONFIRMATION with the cost; nothing is written.
 */
public final class ClanRenameService {
    public static final String AUDIT_ACTION = "clan_rename";
    /** clan_settings key (SettingSpecs), days. */
    public static final String COOLDOWN_KEY = "renameCooldownDays";
    static final long DAY = 86_400L;

    /** What the confirmation line shows. */
    public record Quote(String name, long cost) {}

    private final ModuleContext ctx;
    private final ServiceRegistry services;
    private final Database db;
    private final TagLists lists;
    private final SyncService sync;
    private final AuditLog audit;

    public ClanRenameService(ModuleContext ctx, ServiceRegistry services, TagLists lists, SyncService sync, AuditLog audit) {
        this.ctx = ctx;
        this.services = services;
        this.db = ctx.db();
        this.lists = lists;
        this.sync = sync;
        this.audit = audit;
    }

    private static final class Reject extends SQLException {
        final Result<?> result;
        Reject(ErrorCode code, String detail) { super("rename: " + code, "RENRJ"); this.result = Result.err(code, detail); }
    }

    /** Ok(quote) = renamed (confirmed) ; Err(NEEDS_CONFIRMATION, "name|cost|cooldownSeconds") = all checks passed, ask the player. */
    public CompletableFuture<Result<Quote>> rename(Actor a, String rawName, boolean confirmed) {
        ClansConfig cfg = ctx.cfg();
        if (!cfg.nodeMode.allowsWrites || cfg.readOnly || ctx.settings().get().frozenAll()) return done(Result.err(ErrorCode.NODE_READ_ONLY));
        NodeState st = sync.state();
        if (st == NodeState.READ_ONLY) return done(Result.err(ErrorCode.NODE_READ_ONLY));
        if (st != NodeState.READY) return done(Result.err(ErrorCode.MAINTENANCE));

        Result<TagSanitizer.Sanitized> n = lists.clanName(rawName == null ? "" : rawName.trim(), a.staff());
        if (n instanceof Result.Err<TagSanitizer.Sanitized> e) return done(Result.err(e.code(), e.detail()));
        TagSanitizer.Sanitized clean = ((Result.Ok<TagSanitizer.Sanitized>) n).value();

        PlayerClanView pv = ctx.snapshot().get().players().get(a.uuid());
        if (pv == null) return done(Result.err(ErrorCode.NOT_IN_CLAN));
        if (pv.role() != ClanRole.LEADER) return done(Result.err(ErrorCode.NO_PERMISSION, "rename_leader"));
        final long clanId = pv.clanId();
        return db.tx(tx -> doRename(tx, a, clanId, clean, confirmed))
                .thenCompose(res -> res.isOk() ? sync.refreshClans(List.of(clanId)).thenApply(v -> res) : CompletableFuture.completedFuture(res))
                .exceptionally(this::mapFailure);
    }

    private Result<Quote> doRename(Tx tx, Actor a, long clanId, TagSanitizer.Sanitized clean, boolean confirmed) throws SQLException {
        Optional<ClanRow> opt = ctx.daos().clans().lockById(tx, clanId);
        if (opt.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow clan = opt.get();
        if (clan.state() == ClanState.FROZEN || clan.state() == ClanState.DISBANDED) return Result.err(ErrorCode.STATE_FORBIDS, "rename_frozen");
        Optional<MemberRow> m = ctx.daos().members().byUuid(tx, a.uuid());
        if (m.isEmpty() || m.get().clanId() != clanId || m.get().role() != ClanRole.LEADER) return Result.err(ErrorCode.NO_PERMISSION, "rename_leader");
        if (clan.name().equals(clean.value())) return Result.err(ErrorCode.INVALID_NAME, "rename_same");

        final long now = tx.now();
        long cooldownS = cooldownDays() * DAY;
        if (cooldownS > 0) {
            List<AuditEntry> last = ctx.daos().audit().byClanAction(tx, clanId, AUDIT_ACTION, 1);
            if (!last.isEmpty() && now - last.get(0).at() < cooldownS) {
                return Result.err(ErrorCode.COOLDOWN, "rename:" + (cooldownS - (now - last.get(0).at())));
            }
        }
        boolean sameKey = clan.nameKey().equals(clean.skeleton());   // only capitals / accents change: the key stays ours
        if (!sameKey) {
            Optional<ClanRow> other = ctx.daos().clans().byNameKey(tx, clean.skeleton());
            if (other.isPresent() && other.get().id() != clanId) return Result.err(ErrorCode.NAME_TAKEN);
            if (reservedByOther(tx, clean.skeleton(), clanId, now)) return Result.err(ErrorCode.NAME_TAKEN);
        }
        long cost = Math.max(0L, ctx.settings().get().num(SettingKeys.RENAME_COST));
        if (!confirmed) {
            if (cost > clan.bankDep() + clan.bankPrize()) return Result.err(ErrorCode.INSUFFICIENT_FUNDS, "bank:" + cost);
            return Result.err(ErrorCode.NEEDS_CONFIRMATION, clean.value() + "|" + cost + "|" + cooldownS);
        }

        ClanRow charged = clan;
        if (cost > 0) {
            Optional<BankService> bank = services.find(BankService.class);
            if (bank.isEmpty()) return Result.err(ErrorCode.MAINTENANCE);
            Result<ClanRow> cr = bank.get().chargeInTx(tx, clan, LedgerKind.TAGBUY, cost, "REN:" + clanId + ":" + clan.version());
            if (cr instanceof Result.Err<ClanRow> er) return Result.err(er.code(), er.detail());
            charged = ((Result.Ok<ClanRow>) cr).value();
        }
        ClanRow row = ClanRows.withName(charged, clean.value(), clean.skeleton());
        boolean ok;
        try {
            ok = ctx.daos().clans().updateIfVersion(tx, row, charged.version());
        } catch (SQLException e) {
            if (e instanceof SQLIntegrityConstraintViolationException || e.getErrorCode() == 1062 || "23000".equals(e.getSQLState())) {
                throw new Reject(ErrorCode.NAME_TAKEN, "");
            }
            throw e;
        }
        if (!ok) throw new Reject(ErrorCode.CONFLICT, "rename_changed");
        ctx.daos().events().append(tx, clanId, EventKind.CLAN, charged.version() + 1);
        JsonObject d = new JsonObject();
        d.addProperty("from", clan.name());
        d.addProperty("to", clean.value());
        d.addProperty("paid", cost);
        audit.appendInTx(tx, ActorKind.PLAYER, a.uuid(), clanId, AUDIT_ACTION, d.toString());
        return Result.ok(new Quote(clean.value(), cost));
    }

    /** A live reservation of this name by another clan (a create saga in flight on some node). */
    private static boolean reservedByOther(Tx tx, String nameKey, long clanId, long now) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id FROM clan_name_reservations WHERE name_key=? AND (until_ts=0 OR until_ts>?)")) {
            ps.setString(1, nameKey);
            ps.setLong(2, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) if (rs.getLong(1) != clanId) return true;
            }
        }
        return false;
    }

    private long cooldownDays() {
        String v = ctx.settings().get().raw().get(COOLDOWN_KEY);
        try { return v == null ? 30L : Math.max(0L, Math.min(365L, Long.parseLong(v.trim()))); }
        catch (NumberFormatException e) { return 30L; }
    }

    private static <T> CompletableFuture<Result<T>> done(Result<T> r) { return CompletableFuture.completedFuture(r); }

    @SuppressWarnings("unchecked")
    private <T> Result<T> mapFailure(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof Reject r) return (Result<T>) r.result;
            if (c.getCause() == c) break;
        }
        if (Database.isUnavailable(t)) return Result.err(ErrorCode.MAINTENANCE);
        Throwable root = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        ClansMod.LOGGER.warn("[RiskersClans] rename failure: {}", root.toString());
        return Result.err(ErrorCode.INTERNAL);
    }
}
