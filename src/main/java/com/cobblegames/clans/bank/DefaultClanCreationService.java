package com.cobblegames.clans.bank;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Cooldown;
import com.cobblegames.clans.model.CooldownKind;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.NameReservation;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.tag.StoredTag;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagDefaults;
import com.cobblegames.clans.tag.TagLists;
import com.cobblegames.clans.tag.TagRenderer;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.tag.TierResolver;
import com.cobblegames.clans.tax.TaxMath;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Create-clan saga (design 6.5). One transaction reserves name + tag, pre-assigns the clan id and writes the ledger CREATE row as
 * PENDING (a second founder choosing the same name in another node fails HERE, before any charge). Then Impactor withdraws the cost on
 * the economy thread, and a second transaction inserts the clan + leader and marks the ledger APPLIED. Any failure after the debit
 * becomes an automatic REFUND (see {@link PendingOps}). No GUI and no anvil: name and tag arrive as command arguments.
 */
public final class DefaultClanCreationService implements ClanCreationService {
    private static final Gson GSON = new Gson();
    /** The name/tag reservation lives this long while the saga runs (seconds). */
    private static final long RESERVATION_SECONDS = 900L;

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final SnapshotHolder snapshot;
    private final AuditLog audit;
    private final EconomyPort econ;
    private final PendingOps ops;
    private final ServiceRegistry services;
    private final Set<UUID> creating = ConcurrentHashMap.newKeySet();

    DefaultClanCreationService(Database db, Daos daos, SettingsHolder settings, ConfigManager config, SnapshotHolder snapshot,
                               AuditLog audit, EconomyPort econ, PendingOps ops, ServiceRegistry services) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.config = config;
        this.snapshot = snapshot;
        this.audit = audit;
        this.econ = econ;
        this.ops = ops;
        this.services = services;
        ops.createResumer = op -> completeCreate(op, PendingOps.CREDIT_RETRIES);   // recovery: single attempt, the 60 s task repeats
    }

    record Outcome(PendingOps.Kind kind, ClanRow row, ErrorCode code, String reason) {
        static Outcome created(ClanRow r) { return new Outcome(PendingOps.Kind.CREDITED, r, ErrorCode.INTERNAL, ""); }
        static Outcome already() { return new Outcome(PendingOps.Kind.ALREADY, null, ErrorCode.INTERNAL, ""); }
        static Outcome reject(ErrorCode code, String reason) { return new Outcome(PendingOps.Kind.REJECT, null, code, reason); }
        static Outcome review(String reason) { return new Outcome(PendingOps.Kind.REVIEW, null, ErrorCode.INTERNAL, reason); }
    }

    // ------------------------------------------------------------------ entry point

    @Override
    public CompletableFuture<Result<ClanView>> create(Actor a, String name, TagSpec initialTag) {
        ClansConfig cfg = config.current();
        ClanSettings s = settings.get();
        if (cfg.readOnly || !cfg.nodeMode.allowsWrites) return PendingOps.done(Result.err(ErrorCode.NODE_READ_ONLY));
        if (s.frozenAll()) return PendingOps.done(Result.err(ErrorCode.MAINTENANCE));
        long cost = Math.max(0L, s.createCost());
        if (cost > 0 && (!cfg.economyActive() || !econ.available())) return PendingOps.done(Result.err(ErrorCode.ECONOMY_UNAVAILABLE));

        PendingOps.CreateData data;
        try {
            // Same pipeline as the tag service (reserved words, bad words, allow-list, near-miss review). Fail closed without the lists.
            Optional<TagLists> lists = services.find(TagLists.class);
            if (lists.isEmpty()) return PendingOps.done(Result.err(ErrorCode.MAINTENANCE, "tag_lists_unavailable"));
            Result<TagSanitizer.Sanitized> n = lists.get().clanName(name, a.staff());
            if (n instanceof Result.Err<TagSanitizer.Sanitized> e1) return PendingOps.done(Result.err(e1.code(), e1.detail()));
            Result<TagSanitizer.Sanitized> t = lists.get().tag(initialTag == null ? "" : initialTag.text(), a.staff());
            if (t instanceof Result.Err<TagSanitizer.Sanitized> e2) return PendingOps.done(Result.err(e2.code(), e2.detail()));
            TagSanitizer.Sanitized ns = ((Result.Ok<TagSanitizer.Sanitized>) n).value();
            TagSanitizer.Sanitized ts = ((Result.Ok<TagSanitizer.Sanitized>) t).value();
            // Only the text is taken from the request: colours/emoji/effects are gated by level and rank, so they go through TagService.
            TagSpec spec = new TagSpec(ts.value(), "", "", "", "", "");
            // A near-bad-word tag was already refused by lists.tag above (owner 10-24): there is no PENDING path.
            StoredTag stored = new StoredTag(StoredTag.AUTO, spec, 0L, 0L, false);
            TagRender render = initialRender(spec);
            data = new PendingOps.CreateData(ns.value(), ns.skeleton(), ts.value(), ts.skeleton(), stored.toJson(), GSON.toJson(render),
                    a.name(), a.onlineMode());
        } catch (Throwable t) {
            return PendingOps.done(DefaultBankService.failure(t));
        }
        if (!creating.add(a.uuid())) return PendingOps.done(Result.err(ErrorCode.COOLDOWN, "busy"));

        final PendingOps.CreateData fd = data;
        return PendingOps.flat(db.tx(tx -> prepare(tx, a, fd, s, cost)).<CompletableFuture<Result<ClanView>>>handle((prep, ex) -> {
            if (ex != null) return PendingOps.done(DefaultBankService.<ClanView>failure(ex));
            if (prep instanceof Result.Err<PendingOps.Op> err) return PendingOps.done(Result.<ClanView>err(err.code(), err.detail()));
            PendingOps.Op op = ((Result.Ok<PendingOps.Op>) prep).value();
            ops.inflight.put(op.opId, op);
            return runCreate(op).whenComplete((r, e2) -> op.busy.set(false));
        })).whenComplete((r, e) -> creating.remove(a.uuid()));
    }

    /** Step 1: checks, reservation, pre-assigned id and the PENDING ledger row in a single transaction. */
    Result<PendingOps.Op> prepare(Tx tx, Actor a, PendingOps.CreateData d, ClanSettings s, long cost) throws SQLException {
        long now = tx.now();
        if (daos.members().byUuid(tx, a.uuid()).isPresent()) return Result.err(ErrorCode.ALREADY_IN_CLAN);
        // owner 10-25: no founding playtime requirement (createMinPlaytimeHours is kept only as a dead setting, default 0)
        Optional<Cooldown> cd = daos.social().cooldown(tx, a.uuid(), CooldownKind.CREATE_AFTER_DISBAND, 0L);
        if (cd.isPresent() && cd.get().until() > now) return Result.err(ErrorCode.COOLDOWN, String.valueOf(cd.get().until()));
        if (daos.clans().byNameKey(tx, d.nameKey()).isPresent()) return Result.err(ErrorCode.NAME_TAKEN);
        long clanId = daos.clans().allocateId(tx);
        NameReservation r = new NameReservation(d.nameKey(), d.tagKey(), clanId, a.uuid(), now + RESERVATION_SECONDS);
        // The name was checked against live clans above, so a failed reserve is a live reservation or the tag.
        if (!daos.reservations().reserve(tx, r)) return Result.err(ErrorCode.TAG_TAKEN, "tag_or_reserved_name");
        String opId = "cre-" + UUID.randomUUID();
        LedgerEntry e = new LedgerEntry(0L, opId, "CRE:" + opId, clanId, a.uuid(), LedgerKind.CREATE, cost, LedgerState.PENDING, 0,
                "", 0, 0, tx.node(), now);
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.INTERNAL, "ledger_duplicate");
        PendingOps.Op op = new PendingOps.Op(opId, LedgerKind.CREATE, a.uuid(), clanId, cost);
        op.create = d;
        return Result.ok(op);
    }

    /** Step 2: debit (skipped when the cost is 0), persist step=1, then complete. */
    private CompletableFuture<Result<ClanView>> runCreate(PendingOps.Op op) {
        if (op.amount <= 0) {
            return ops.markWithdrawn(op).thenCompose(v -> completeCreate(op, 0));
        }
        return ops.withdraw(op.uuid, op.amount).thenCompose(r -> {
            switch (r.status()) {
                case FAILED:
                    return ops.abort(op, "WITHDRAW_FAILED").thenApply(v -> Result.<ClanView>err(ErrorCode.INSUFFICIENT_FUNDS));
                case AMBIGUOUS:
                    return ops.review(op, "AMBIGUOUS_WITHDRAW", false)
                            .thenApply(v -> Result.<ClanView>err(ErrorCode.TIMEOUT, "review"));
                case SUCCESS:
                default:
                    if (!BankMath.deltaMatches(r.balanceBefore(), r.balanceAfter(), op.amount)) {
                        ClansMod.LOGGER.warn("[RiskersClans] creacion {}: saldo {} -> {} no coincide con {}", op.opId,
                                r.balanceBefore(), r.balanceAfter(), op.amount);
                    }
                    return ops.markWithdrawn(op).thenCompose(v -> completeCreate(op, 0));
            }
        });
    }

    // ------------------------------------------------------------------ step 3: the clan insert (or the compensation)

    /** @param attempt number of in-line retries already used; pass CREDIT_RETRIES for a single attempt (recovery). */
    private CompletableFuture<Result<ClanView>> completeCreate(PendingOps.Op op, int attempt) {
        return PendingOps.flat(db.tx(tx -> applyCreate(tx, op)).<CompletableFuture<Result<ClanView>>>handle((o, ex) -> {
            if (ex == null) return settle(op, o);
            if (PendingOps.isTransient(ex)) {
                if (attempt < PendingOps.CREDIT_RETRIES) {
                    return PendingOps.delay(PendingOps.RETRY_DELAY_SECONDS).thenCompose(x -> completeCreate(op, attempt + 1));
                }
                ClansMod.LOGGER.warn("[RiskersClans] creacion {} pendiente de recuperacion: {}", op.opId, ex.toString());
                return PendingOps.done(Result.<ClanView>err(ErrorCode.MAINTENANCE, "pending_recovery"));
            }
            Throwable root = PendingOps.unwrap(ex);
            ErrorCode code = root instanceof SQLIntegrityConstraintViolationException ? ErrorCode.NAME_TAKEN : ErrorCode.INTERNAL;
            ClansMod.LOGGER.error("[RiskersClans] creacion {} rechazada tras el cobro, reembolso: {}", op.opId, root.toString());
            return refundAs(op, "create_error", code);
        }));
    }

    Outcome applyCreate(Tx tx, PendingOps.Op op) throws SQLException {
        Optional<LedgerEntry> le = daos.ledger().byOpId(tx, op.opId);
        if (le.isEmpty()) return Outcome.review("ledger_missing");
        if (le.get().state() == LedgerState.APPLIED) return Outcome.already();
        if (le.get().state() != LedgerState.PENDING) return Outcome.review("state_" + le.get().state());
        PendingOps.CreateData d = op.create;
        if (d == null) return Outcome.reject(ErrorCode.INTERNAL, "create_data_lost");
        long now = tx.now();
        if (daos.members().byUuid(tx, op.uuid).isPresent()) return Outcome.reject(ErrorCode.ALREADY_IN_CLAN, "already_in_clan");
        if (daos.reservations().byClanId(tx, op.clanId).isEmpty()) {
            // The reservation expired while the saga was parked: take it again or give up (and refund).
            NameReservation again = new NameReservation(d.nameKey(), d.tagKey(), op.clanId, op.uuid, now + 60L);
            if (!daos.reservations().reserve(tx, again)) return Outcome.reject(ErrorCode.NAME_TAKEN, "name_lost");
        }
        ClanSettings s = settings.get();
        long holidayEnd = TaxMath.founderHolidayEnd(now, s.num(SettingKeys.FOUNDER_WEEKS), new com.cobblegames.clans.week.WeekCalendar(holidayZone()));
        ClanRow row = new ClanRow(op.clanId, d.name(), d.nameKey(), d.tagText(), d.tagKey(), d.tagSpecJson(), d.tagRenderJson(),
                ClanState.ACTIVE, 0, 0, 0, 0L,
                1, 0L, 0, 0L, 0L,
                op.uuid, 0, 0L, "",
                Recruiting.REQUEST, "", 0, 0, "", 0L,
                now, 0L, 0L, 0L,
                holidayEnd, 0L, now, 0L, 0L, 1L);
        daos.clans().insertWithId(tx, row);   // a UNIQUE violation (name/tag race) throws and rolls the whole step back
        MemberRow leader = new MemberRow(op.uuid, op.clanId, ClanRole.LEADER, now, now, d.playerName(), d.onlineMode(), 0L);
        if (!daos.members().insert(tx, leader)) throw new IllegalStateException("leader already belongs to a clan: " + op.uuid);
        daos.reservations().release(tx, op.clanId);
        if (!daos.ledger().transition(tx, op.opId, LedgerState.PENDING, LedgerState.APPLIED, "")) {
            throw new IllegalStateException("ledger transition lost for " + op.opId);
        }
        daos.clans().touch(tx, op.clanId, EventKind.CLAN);
        seedMissions(tx, op.clanId, now);
        JsonObject j = new JsonObject();
        j.addProperty("op", op.opId);
        j.addProperty("name", d.name());
        j.addProperty("tag", d.tagText());
        j.addProperty("cost", op.amount);
        j.addProperty("holidayUntil", holidayEnd);
        PendingOps.auditTx(audit, tx, ActorKind.PLAYER, op.uuid, op.clanId, "CLAN_CREATED", j);
        return Outcome.created(row);
    }

    /** A new clan gets the current week's missions right away (the mission module and its generator are looked up lazily; absent = nothing to seed). */
    private void seedMissions(Tx tx, long clanId, long now) throws SQLException {
        if (services == null) return;
        Optional<com.cobblegames.clans.week.MissionGenerator> gen = services.find(com.cobblegames.clans.week.MissionGenerator.class);
        Optional<com.cobblegames.clans.mission.MissionPool> pool = services.find(com.cobblegames.clans.mission.MissionPool.class);
        if (gen.isEmpty() || pool.isEmpty()) return;
        int week = new com.cobblegames.clans.week.WeekCalendar(holidayZone()).weekIdOf(now);
        com.cobblegames.clans.mission.MissionSeeding.seed(tx, daos, gen.get(), pool.get(), clanId, week);
    }

    private java.time.ZoneId holidayZone() {
        try { return java.time.ZoneId.of(config.current().timezone); } catch (RuntimeException e) { return java.time.ZoneId.of("America/Santiago"); }
    }

    private CompletableFuture<Result<ClanView>> settle(PendingOps.Op op, Outcome o) {
        switch (o.kind()) {
            case CREDITED:
            case ALREADY:
                op.stage = 4;
                ops.inflight.remove(op.opId);
                return ops.refreshClan(op.clanId).thenApply(v -> {
                    // Proper tag render (tier, colours) is computed off the hot path by the tag module.
                    resolveTier(op.clanId);
                    Optional<ClanView> view = snapshot.get().clan(op.clanId);
                    if (view.isPresent()) return Result.ok(view.get());
                    if (o.row() != null) return Result.ok(fallbackView(o.row(), op));
                    return Result.<ClanView>err(ErrorCode.CONFLICT, "already_created");
                });
            case REJECT:
                return refundAs(op, o.reason(), o.code());
            case REVIEW:
            default:
                op.stage = 4;
                ops.inflight.remove(op.opId);
                return PendingOps.done(Result.err(ErrorCode.INTERNAL, "review:" + o.reason()));
        }
    }

    private CompletableFuture<Result<ClanView>> refundAs(PendingOps.Op op, String reason, ErrorCode code) {
        return ops.refund(op, reason).thenApply(r -> {
            switch (r) {
                case REFUNDED: return Result.<ClanView>err(code, "refunded");
                case PENDING: return Result.<ClanView>err(ErrorCode.MAINTENANCE, "refund_pending");
                case REVIEW:
                default: return Result.<ClanView>err(ErrorCode.INTERNAL, "review:refund");
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    private void resolveTier(long clanId) {
        try {
            services.find(TierResolver.class).ifPresent(t -> t.resolveClan(clanId).exceptionally(e -> {
                ClansMod.LOGGER.warn("[RiskersClans] resolver tier del clan nuevo {} fallo: {}", clanId, e.toString());
                return null;
            }));
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] TierResolver no disponible: {}", t.toString());
        }
    }

    /** Real renderer when the tag module is up; otherwise a plain bracketed tag until TierResolver re-renders it. */
    private TagRender initialRender(TagSpec spec) {
        try {
            Optional<TagCatalog> cat = services.find(TagCatalog.class);
            if (cat.isPresent()) return TagRenderer.render(spec, 0, ClanState.ACTIVE, cat.get());
        } catch (Throwable t) {
            ClansMod.LOGGER.debug("[RiskersClans] render inicial por defecto: {}", t.toString());
        }
        String plain = "[" + spec.text() + "]";
        return new TagRender(plain, plain, plain, plain);
    }

    private ClanView fallbackView(ClanRow r, PendingOps.Op op) {
        ClanSettings s = settings.get();
        TagRender render;
        try {
            render = GSON.fromJson(r.tagRenderJson(), TagRender.class);
        } catch (RuntimeException e) {
            render = TagRender.EMPTY;
        }
        String leaderName = op.create == null ? "" : op.create.playerName();
        return new ClanView(r.id(), r.name(), render == null ? TagRender.EMPTY : render, r.state(), r.level(), r.xp(), s.slots(r.level()), 1,
                r.bankDep(), r.bankPrize(), r.leaderUuid(), leaderName, r.recruiting(), r.motto(), r.streak(), Division.BRONZE, 0,
                TaxMath.amountDue(s, r.level(), 1, 1), List.of(), List.of(r.leaderUuid()), r.version() + 1);
    }
}
