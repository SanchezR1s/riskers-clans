package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.config.ClansConfig;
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
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SyncService;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Tag editing and previews (design 5.5 editor, driven by commands: Ceremony GUIs call /clan tag ...).
 * All IO is asynchronous: LuckPerms through the resolver, JDBC on the DB thread, results back via futures (the command layer moves to the
 * main thread with MainThread.apply). {@link #preview} and {@link #unlocks} read the snapshot only.
 */
public final class DefaultTagService implements TagService {
    static final long TAG_COOLDOWN_SECONDS = 7L * 24 * 3600;

    private final ModuleContext ctx;
    private final ServiceRegistry services;
    private final Database db;
    private final TagCatalog catalog;
    private final TagLists lists;
    private final DefaultTierResolver resolver;
    private final SyncService sync;
    private final AuditLog audit;

    public DefaultTagService(ModuleContext ctx, ServiceRegistry services, TagCatalog catalog, TagLists lists,
                             DefaultTierResolver resolver, SyncService sync, AuditLog audit) {
        this.ctx = ctx;
        this.services = services;
        this.db = ctx.db();
        this.catalog = catalog;
        this.lists = lists;
        this.resolver = resolver;
        this.sync = sync;
        this.audit = audit;
    }

    /** Rolls the transaction back and carries the Result the caller must see. */
    private static final class Reject extends SQLException {
        final Result<?> result;
        Reject(ErrorCode code, String detail) { super("tag: " + code, "TAGRJ"); this.result = Result.err(code, detail); }
    }

    // ---------------------------------------------------------------- setTag
    @Override
    public CompletableFuture<Result<TagRender>> setTag(Actor a, TagSpec spec) {
        Optional<Result<TagRender>> gate = gate();
        if (gate.isPresent()) return CompletableFuture.completedFuture(gate.get());

        TagSpec s = TagPolicy.normalize(spec);
        Result<TagSanitizer.Sanitized> text = lists.tag(s.text(), a.staff());
        if (text instanceof Result.Err<TagSanitizer.Sanitized> e) return done(Result.err(e.code(), e.detail()));
        TagSanitizer.Sanitized clean = ((Result.Ok<TagSanitizer.Sanitized>) text).value();
        TagSpec cleaned = new TagSpec(clean.value(), s.emoji().toLowerCase(java.util.Locale.ROOT), s.bracket().toLowerCase(java.util.Locale.ROOT),
                s.color().toLowerCase(java.util.Locale.ROOT), s.effect().toLowerCase(java.util.Locale.ROOT), s.nameColor().toLowerCase(java.util.Locale.ROOT));
        Result<List<TagCatalog.Item>> items = TagPolicy.items(cleaned, catalog);
        if (items instanceof Result.Err<List<TagCatalog.Item>> e) return done(Result.err(e.code(), e.detail()));
        List<TagCatalog.Item> itemList = ((Result.Ok<List<TagCatalog.Item>>) items).value();

        PlayerClanView pv = ctx.snapshot().get().players().get(a.uuid());
        if (pv == null) return done(Result.err(ErrorCode.NOT_IN_CLAN));
        if (pv.role() != ClanRole.LEADER) return done(Result.err(ErrorCode.NO_PERMISSION, "tag_leader"));
        final long clanId = pv.clanId();

        // fresh paid rank first (async, off every game thread); the transaction below never calls LuckPerms
        CompletableFuture<TierMath.RankInfo> rankF = resolver.fetchRank(a.uuid(), a.onlineMode())
                .exceptionally(t -> null);
        return rankF.thenCompose(rank -> db.tx(tx -> doSet(tx, a, clanId, cleaned, clean, itemList, rank)))
                .thenCompose(res -> afterCommit(res, clanId))
                .exceptionally(this::mapFailure);
    }

    private Result<TagRender> doSet(Tx tx, Actor a, long clanId, TagSpec cleaned, TagSanitizer.Sanitized clean,
                                    List<TagCatalog.Item> items, TierMath.RankInfo rank) throws SQLException {
        Optional<ClanRow> opt = ctx.daos().clans().lockById(tx, clanId);
        if (opt.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow clan = opt.get();
        if (clan.state() == ClanState.FROZEN || clan.state() == ClanState.DISBANDED) {
            return Result.err(ErrorCode.STATE_FORBIDS, "tag_frozen");
        }
        Optional<MemberRow> m = ctx.daos().members().byUuid(tx, a.uuid());
        if (m.isEmpty() || m.get().clanId() != clanId || m.get().role() != ClanRole.LEADER) {
            return Result.err(ErrorCode.NO_PERMISSION, "tag_leader");
        }
        final long now = tx.now();
        StoredTag cur = StoredTag.parse(clan.tagSpecJson());
        int realTier = rank != null ? rank.tier() : clan.leaderTier();
        String rankKey = rank != null ? rank.key() : clan.selectedByRank();

        Optional<String> lock = TagPolicy.firstLock(items, clan.level(), realTier);
        if (lock.isPresent()) return Result.err(ErrorCode.LOCKED_TIER, lock.get());

        if (!cur.showsDefault() && cur.spec.equals(cleaned) && cur.status.equals(StoredTag.APPROVED)) {
            return Result.ok(TagRenderJson.fromJson(clan.tagRenderJson())); // nothing to change: no charge
        }
        boolean reset = cur.status.equals(StoredTag.REJECTED) || cur.status.equals(StoredTag.DEFAULT);
        // Creation stamps tag_changed_at = created_at (same tx): that is not a change. 0.1.3 fix: before, every new clan got the 7-day
        // cooldown on its FIRST colour change ("el primero es gratis"), so no clan could ever apply a colour in its first week.
        boolean neverChanged = clan.tagChangedAt() == 0 || clan.tagChangedAt() == clan.createdAt();
        if (!reset && !neverChanged && now - clan.tagChangedAt() < com.cobblegames.clans.config.LiveRules.get().tagChangeCooldownS()) {
            return Result.err(ErrorCode.COOLDOWN, "tag:" + (com.cobblegames.clans.config.LiveRules.get().tagChangeCooldownS() - (now - clan.tagChangedAt())));
        }

        boolean free = neverChanged || reset;
        long amount = free ? 0L : ctx.settings().get().num(SettingKeys.TAG_CHANGE_COST);
        ClanRow charged = clan;
        long paidDep = 0, paidPrize = 0;
        if (amount > 0) {
            Optional<BankService> bank = services.find(BankService.class);
            if (bank.isEmpty()) return Result.err(ErrorCode.MAINTENANCE);
            Result<ClanRow> cr = bank.get().chargeInTx(tx, clan, LedgerKind.TAGBUY, amount, "tag:" + clanId + ":" + clan.version());
            if (cr instanceof Result.Err<ClanRow> er) return Result.err(er.code(), er.detail());
            charged = ((Result.Ok<ClanRow>) cr).value();
            paidDep = clan.bankDep() - charged.bankDep();
            paidPrize = clan.bankPrize() - charged.bankPrize();
        }

        final String status = StoredTag.AUTO; // near-bad-word tags never get here: TagLists.tag refuses them (owner 10-24)
        StoredTag neu = new StoredTag(status, cleaned, paidDep, paidPrize, false);
        TagRender render = neu.render(TagPolicy.effectiveTier(clan.level(), realTier), clan.state(), catalog);
        ClanRow row = ClanRows.withTag(charged, cleaned.text(), clean.skeleton(), neu.toJson(), TagRenderJson.toJson(render),
                realTier, 0L, rankKey, now);
        write(tx, row, charged.version());
        ctx.daos().events().append(tx, clanId, EventKind.TAG, charged.version() + 1);
        JsonObject d = new JsonObject();
        d.addProperty("tag", cleaned.text());
        d.addProperty("status", status);
        d.addProperty("paid", amount);
        audit.appendInTx(tx, ActorKind.PLAYER, a.uuid(), clanId, "tag_set", d.toString());
        resolver.noteLeaderTier(clanId, realTier);
        if (rank != null) resolver.noteRank(a.uuid(), rank);
        return Result.ok(render);
    }

    /** updateIfVersion with duplicate-key and conflict translated into rollbacks carrying the right ErrorCode. */
    private void write(Tx tx, ClanRow row, long expectedVersion) throws SQLException {
        boolean ok;
        try {
            ok = ctx.daos().clans().updateIfVersion(tx, row, expectedVersion);
        } catch (SQLException e) {
            if (e instanceof SQLIntegrityConstraintViolationException || e.getErrorCode() == 1062 || "23000".equals(e.getSQLState())) {
                throw new Reject(ErrorCode.TAG_TAKEN, "tag");
            }
            throw e;
        }
        if (!ok) throw new Reject(ErrorCode.CONFLICT, "tag_changed");
    }

    // ---------------------------------------------------------------- preview / unlocks (snapshot only)
    @Override
    public Result<TagRender> preview(Actor a, TagSpec spec) {
        TagSpec s = TagPolicy.normalize(spec);
        String text = s.text().isEmpty() ? TagDefaults.DEFAULT_TEXT : s.text();
        Result<TagSanitizer.Sanitized> t = lists.tag(text, true);
        if (t instanceof Result.Err<TagSanitizer.Sanitized> e) return Result.err(e.code(), e.detail());
        TagSpec cleaned = new TagSpec(((Result.Ok<TagSanitizer.Sanitized>) t).value().value(), s.emoji().toLowerCase(java.util.Locale.ROOT),
                s.bracket().toLowerCase(java.util.Locale.ROOT), s.color().toLowerCase(java.util.Locale.ROOT),
                s.effect().toLowerCase(java.util.Locale.ROOT), s.nameColor().toLowerCase(java.util.Locale.ROOT));
        Result<List<TagCatalog.Item>> items = TagPolicy.items(cleaned, catalog);
        if (items instanceof Result.Err<List<TagCatalog.Item>> e) return Result.err(e.code(), e.detail());
        // the preview shows the look even when locked (the GUI shows the lock reason next to it)
        return Result.ok(TagRenderer.render(cleaned, TagPolicy.MAX_TIER, ClanState.ACTIVE, catalog));
    }

    @Override
    public List<UnlockInfo> unlocks(long clanId) {
        ClanSnapshot snap = ctx.snapshot().get();
        Optional<ClanView> clan = snap.clan(clanId);
        int level = clan.map(ClanView::level).orElse(1);
        int rankTier = resolver.knownLeaderTier(clanId).orElse(1);
        List<UnlockInfo> out = new ArrayList<>();
        for (String kind : List.of(TagPolicy.KIND_COLOR, TagPolicy.KIND_BRACKET, TagPolicy.KIND_EMOJI, TagPolicy.KIND_EFFECT, TagPolicy.KIND_CUSTOM)) {
            for (TagCatalog.Item it : catalog.all(kind)) {
                Optional<String> why = TagPolicy.lockReason(it, level, rankTier);
                out.add(new UnlockInfo(kind, it.id(), why.isEmpty(), why.orElse(""), it.displayName()));
            }
        }
        return out;
    }

    @Override
    public String itemText(String kind, String id, String field) {
        Optional<TagCatalog.Item> it = catalog.find(kind, id);
        if (it.isEmpty()) return "";
        return switch (field) {
            case "name" -> it.get().displayName();
            case "lore" -> it.get().lore() == null ? "" : it.get().lore();
            case "category" -> it.get().category() == null ? "" : it.get().category();
            default -> "";
        };
    }

    // ---------------------------------------------------------------- staff
    @Override
    public CompletableFuture<Result<Ack>> adminSetTag(Actor admin, long clanId, TagSpec spec) {
        Optional<Result<Ack>> gate = gate();
        if (gate.isPresent()) return CompletableFuture.completedFuture(gate.get());
        TagSpec s = TagPolicy.normalize(spec);
        Result<TagSanitizer.Sanitized> t = lists.tag(s.text(), true);
        if (t instanceof Result.Err<TagSanitizer.Sanitized> e) return done(Result.err(e.code(), e.detail()));
        TagSanitizer.Sanitized clean = ((Result.Ok<TagSanitizer.Sanitized>) t).value();
        TagSpec cleaned = new TagSpec(clean.value(), s.emoji().toLowerCase(java.util.Locale.ROOT), s.bracket().toLowerCase(java.util.Locale.ROOT),
                s.color().toLowerCase(java.util.Locale.ROOT), s.effect().toLowerCase(java.util.Locale.ROOT), s.nameColor().toLowerCase(java.util.Locale.ROOT));
        Result<List<TagCatalog.Item>> items = TagPolicy.items(cleaned, catalog);
        if (items instanceof Result.Err<List<TagCatalog.Item>> e) return done(Result.err(e.code(), e.detail()));

        return db.tx(tx -> {
                    Optional<ClanRow> opt = ctx.daos().clans().lockById(tx, clanId);
                    if (opt.isEmpty()) return Result.<Ack>err(ErrorCode.NOT_FOUND);
                    ClanRow clan = opt.get();
                    StoredTag neu = new StoredTag(StoredTag.FORCED, cleaned, 0, 0, false);
                    TagRender render = neu.render(TagPolicy.MAX_TIER, clan.state(), catalog);
                    ClanRow row = ClanRows.withTag(clan, cleaned.text(), clean.skeleton(), neu.toJson(), TagRenderJson.toJson(render),
                            clan.leaderTier(), clan.tierGraceUntil(), clan.selectedByRank(), clan.tagChangedAt());
                    write(tx, row, clan.version());
                    ctx.daos().events().append(tx, clanId, EventKind.TAG, clan.version() + 1);
                    JsonObject d = new JsonObject();
                    d.addProperty("tag", cleaned.text());
                    audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), clanId, "tag_forced", d.toString());
                    return Result.<Ack>ok(Ack.OK);
                })
                .thenCompose(res -> {
                    if (!res.isOk()) return CompletableFuture.completedFuture(res);
                    ctx.peers().webhook().post("Tag forzado por " + admin.name() + ": [" + cleaned.text() + "] (clan " + clanId + ")");
                    return sync.refreshClans(List.of(clanId)).thenApply(v -> res);
                })
                .exceptionally(t2 -> this.<Ack>mapFailure(t2));
    }

    @Override
    public CompletableFuture<List<ClanRow>> reviewQueue() {
        return db.read(tx -> {
            List<ClanRow> out = new ArrayList<>();
            for (ClanRow r : ctx.daos().clans().allLive(tx)) {
                if (StoredTag.parse(r.tagSpecJson()).inReviewQueue()) out.add(r);
            }
            // PENDING first, then oldest change first
            out.sort(Comparator.comparing((ClanRow r) -> StoredTag.parse(r.tagSpecJson()).status.equals(StoredTag.PENDING) ? 0 : 1)
                    .thenComparingLong(ClanRow::tagChangedAt));
            return out;
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> reviewDecision(Actor admin, long clanId, boolean approve) {
        Optional<Result<Ack>> gate = gate();
        if (gate.isPresent()) return CompletableFuture.completedFuture(gate.get());
        record Outcome(Result<Ack> result, long refundDep, long refundPrize, String tagText) {}
        return db.tx(tx -> {
                    Optional<ClanRow> opt = ctx.daos().clans().lockById(tx, clanId);
                    if (opt.isEmpty()) return new Outcome(Result.err(ErrorCode.NOT_FOUND), 0, 0, "");
                    ClanRow clan = opt.get();
                    StoredTag cur = StoredTag.parse(clan.tagSpecJson());
                    if (!cur.inReviewQueue()) {
                        return new Outcome(Result.err(ErrorCode.STATE_FORBIDS, "tag_not_pending"), 0, 0, "");
                    }
                    ClanRow row;
                    long refundDep = 0, refundPrize = 0;
                    if (approve) {
                        StoredTag neu = cur.withStatus(StoredTag.APPROVED);
                        ClanRow base = ClanRows.withTier(clan, neu.toJson(), clan.tagRenderJson(), clan.leaderTier(), clan.tierGraceUntil(), clan.selectedByRank());
                        row = DefaultTierResolver.recompute(base, new TierMath.RankInfo(clan.leaderTier(), clan.selectedByRank()), false, tx.now(), catalog);
                    } else {
                        StoredTag neu = new StoredTag(StoredTag.REJECTED, cur.spec, cur.paidDep, cur.paidPrize, false);
                        TagRender render = neu.render(0, clan.state(), catalog);
                        row = ClanRows.withTag(clan, TagDefaults.DEFAULT_TEXT, TagDefaults.defaultKey(clanId), neu.toJson(),
                                TagRenderJson.toJson(render), clan.leaderTier(), clan.tierGraceUntil(), clan.selectedByRank(), clan.tagChangedAt());
                        refundDep = cur.paidDep;
                        refundPrize = cur.paidPrize;
                    }
                    write(tx, row, clan.version());
                    ctx.daos().events().append(tx, clanId, EventKind.TAG, clan.version() + 1);
                    JsonObject d = new JsonObject();
                    d.addProperty("tag", cur.spec.text());
                    d.addProperty("approved", approve);
                    audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), clanId, approve ? "tag_approved" : "tag_rejected", d.toString());
                    return new Outcome(Result.ok(Ack.OK), refundDep, refundPrize, cur.spec.text());
                })
                .thenCompose(o -> {
                    if (!o.result().isOk()) return CompletableFuture.completedFuture(o.result());
                    CompletableFuture<Result<Ack>> refund = CompletableFuture.completedFuture(o.result());
                    if (o.refundDep() + o.refundPrize() > 0) {
                        Optional<BankService> bank = services.find(BankService.class);
                        if (bank.isPresent()) {
                            refund = bank.get().adminAdjust(admin, clanId, o.refundDep(), o.refundPrize(), "Reembolso: tag rechazado [" + o.tagText() + "]")
                                    .handle((r, err) -> {
                                        if (err != null || r == null || !r.isOk()) {
                                            ClansMod.LOGGER.warn("[RiskersClans] reembolso de tag del clan {} fallido; hacerlo con /clanadmin banco ajustar", clanId);
                                        }
                                        return Result.<Ack>ok(Ack.OK);
                                    });
                        } else {
                            ClansMod.LOGGER.warn("[RiskersClans] sin BankService: reembolso de tag del clan {} pendiente", clanId);
                        }
                    }
                    final CompletableFuture<Result<Ack>> after = refund;
                    return after.thenCompose(r -> sync.refreshClans(List.of(clanId)).thenApply(v -> r));
                })
                .exceptionally(t -> this.<Ack>mapFailure(t));
    }

    // ---------------------------------------------------------------- helpers
    private CompletableFuture<Result<TagRender>> afterCommit(Result<TagRender> res, long clanId) {
        if (!res.isOk()) return CompletableFuture.completedFuture(res);
        return sync.refreshClans(List.of(clanId)).thenApply(v -> res);
    }

    private <T> Optional<Result<T>> gate() {
        ClansConfig cfg = ctx.cfg();
        if (!cfg.nodeMode.allowsWrites || cfg.readOnly || ctx.settings().get().frozenAll()) {
            return Optional.of(Result.err(ErrorCode.NODE_READ_ONLY));
        }
        NodeState st = sync.state();
        if (st == NodeState.READ_ONLY) return Optional.of(Result.err(ErrorCode.NODE_READ_ONLY));
        if (st != NodeState.READY) return Optional.of(Result.err(ErrorCode.MAINTENANCE));
        return Optional.empty();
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
        ClansMod.LOGGER.warn("[RiskersClans] tag service failure: {}", root.toString());
        return Result.err(ErrorCode.INTERNAL);
    }

    static String human(long seconds) {
        long d = seconds / 86400, h = (seconds % 86400) / 3600, m = (seconds % 3600) / 60;
        if (d > 0) return d + " d " + h + " h";
        if (h > 0) return h + " h " + m + " min";
        return Math.max(1, m) + " min";
    }
}
