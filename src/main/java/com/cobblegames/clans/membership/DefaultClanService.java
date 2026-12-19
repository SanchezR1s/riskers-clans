package com.cobblegames.clans.membership;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanBan;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Cooldown;
import com.cobblegames.clans.model.CooldownKind;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.Invite;
import com.cobblegames.clans.model.JoinRequest;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Notice;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.tag.TierResolver;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.text.Text;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * Membership and roles (design 8.1-8.3). Every write is ONE transaction on the DB thread that:
 * (1) takes the clan row FOR UPDATE as its FIRST statement (the read view of the following plain SELECTs is created after the lock, so it
 * sees every committed membership change), (2) re-reads the ACTOR's row and role inside the lock, (3) validates, (4) writes
 * members/cooldowns/invites + clans.version bump + clan_events + audit. After the commit the touched clans are refreshed in this
 * node's snapshot (read-your-write) and only then notifications are sent and the future completes.
 * Nothing here blocks: no get()/join(), no JDBC outside Database.tx/read. Display nodes and read-only nodes answer NODE_READ_ONLY.
 */
public final class DefaultClanService implements ClanService, MembershipQueries {

    private final Database db;
    private final Daos daos;
    private final SyncService sync;
    private final AuditLog audit;
    private final DisbandService disband;
    private final SnapshotHolder snapshot;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final Supplier<Optional<TierResolver>> tiers;
    private final Supplier<Notifier> notifier;

    public DefaultClanService(Database db, Daos daos, SyncService sync, AuditLog audit, DisbandService disband, SnapshotHolder snapshot,
                              SettingsHolder settings, ConfigManager config, Supplier<Optional<TierResolver>> tiers, Supplier<Notifier> notifier) {
        this.db = db; this.daos = daos; this.sync = sync; this.audit = audit; this.disband = disband; this.snapshot = snapshot;
        this.settings = settings; this.config = config; this.tiers = tiers; this.notifier = notifier;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    @FunctionalInterface
    private interface Body<T> { Outcome<T> run(Tx tx) throws SQLException; }

    @FunctionalInterface
    private interface ClanBody<T> { Outcome<T> run(Ctx c) throws SQLException; }

    /** Locked clan + the actor's membership row, both read inside the transaction. */
    private record Ctx(Tx tx, ClanRow clan, MemberRow me, long now) {
        ClanRole role() { return me.role(); }
    }

    private static <T> CompletableFuture<T> done(T v) { return CompletableFuture.completedFuture(v); }

    private <T> Result<T> gate() {
        ClansConfig cfg = config.current();
        if (!cfg.nodeMode.allowsWrites || cfg.readOnly) return Result.err(ErrorCode.NODE_READ_ONLY);
        NodeState st = sync.state();
        if (st == NodeState.BOOTING || st == NodeState.DB_DOWN || st == NodeState.DISABLED) return Result.err(ErrorCode.MAINTENANCE);
        if (st == NodeState.READ_ONLY) return Result.err(ErrorCode.NODE_READ_ONLY);
        return null;
    }

    private <T> Result<T> fail(Throwable e) {
        Throwable c = e;
        while ((c instanceof CompletionException || c instanceof java.util.concurrent.ExecutionException) && c.getCause() != null) c = c.getCause();
        if (Database.isUnavailable(c)) return Result.err(ErrorCode.MAINTENANCE);
        ClansMod.LOGGER.warn("[RiskersClans] membership: {}", c.toString());
        return Result.err(ErrorCode.INTERNAL);
    }

    private <T> CompletableFuture<Result<T>> exec(Body<T> body) {
        CompletableFuture<Outcome<T>> f;
        try {
            f = db.tx(tx -> body.run(tx));
        } catch (RuntimeException e) {
            return done(this.<T>fail(e));
        }
        return f.thenCompose(o -> this.finish(o)).exceptionally(e -> this.<T>fail(e));
    }

    private <T> CompletableFuture<Result<T>> finish(Outcome<T> o) {
        CompletableFuture<Void> refreshed = o.refresh.isEmpty() ? done(null) : sync.refreshClans(o.refresh).exceptionally(e -> null);
        return refreshed.thenApply(v -> {
            for (Runnable r : o.after) {
                try { r.run(); } catch (RuntimeException ignored) { /* a notification must never fail a committed change */ }
            }
            return o.result;
        });
    }

    /** Actor's clan id: snapshot first (no IO); on a miss one async read, so a stale snapshot cannot hide a membership. */
    private CompletableFuture<Optional<Long>> clanIdOf(UUID uuid) {
        Optional<Long> hit = snapshot.get().playerOf(uuid).map(p -> p.clanId());
        if (hit.isPresent()) return done(hit);
        return db.read(tx -> daos.members().byUuid(tx, uuid).map(MemberRow::clanId)).exceptionally(e -> Optional.empty());
    }

    private CompletableFuture<Optional<Long>> clanIdByName(String name) {
        String n = name == null ? "" : name.trim();
        for (ClanView v : snapshot.get().clans().values()) {
            if (v.name().equalsIgnoreCase(n)) return done(Optional.of(v.id()));
        }
        if (n.isEmpty()) return done(Optional.empty());
        // Negative cache: a macro spamming a non-existent name must not queue one table scan per call on the shared DB thread.
        String nk = n.toLowerCase(java.util.Locale.ROOT);
        Long until = missingNames.get(nk);
        long nowMs = System.currentTimeMillis();
        if (until != null && until > nowMs) return done(Optional.empty());
        // Snapshot miss (a clan created on another node a moment ago): one async read of the live clans by exact name. The table is a few
        // hundred rows at most, and this avoids depending on the name_key skeleton function here.
        return db.read(tx -> {
            for (ClanRow r : daos.clans().allLive(tx)) {
                if (r.state() != ClanState.DISBANDED && r.name().equalsIgnoreCase(n)) return Optional.of(r.id());
            }
            return Optional.<Long>empty();
        }).thenApply(r -> {
            if (r.isEmpty()) {
                if (missingNames.size() > 256) missingNames.clear();
                missingNames.put(nk, System.currentTimeMillis() + 5_000L);
            }
            return r;
        }).exceptionally(e -> Optional.empty());
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Long> missingNames = new java.util.concurrent.ConcurrentHashMap<>();

    /** Runs {@code body} in the actor's clan, with the clan locked and the actor re-read (role from the DB, never the cache). */
    private <T> CompletableFuture<Result<T>> inClan(Actor a, ClanBody<T> body) {
        Result<T> g = gate();
        if (g != null) return done(g);
        return clanIdOf(a.uuid()).thenCompose(idOpt -> {
            if (idOpt.isEmpty()) return done(Result.<T>err(ErrorCode.NOT_IN_CLAN));
            long id = idOpt.get();
            return this.<T>exec(tx -> {
                ClanRow clan = daos.clans().lockById(tx, id).orElse(null);
                if (clan == null || clan.state() == ClanState.DISBANDED) return Outcome.<T>err(ErrorCode.NOT_IN_CLAN);
                MemberRow me = daos.members().byUuid(tx, a.uuid()).orElse(null);
                if (me == null || me.clanId() != id) return Outcome.<T>err(ErrorCode.NOT_IN_CLAN);
                return body.run(new Ctx(tx, clan, me, tx.now()));
            });
        });
    }

    private void notifyPlayer(UUID u, Supplier<Text> t) {
        Notifier n = notifier.get();
        if (n != null) n.toPlayer(u, t.get());
    }

    private void notifyClan(long clanId, Supplier<Text> t) {
        Notifier n = notifier.get();
        if (n != null) n.toClan(clanId, t.get());
    }

    private void auditTx(Tx tx, ActorKind kind, UUID who, long clanId, String action, Object... kv) throws SQLException {
        audit.appendInTx(tx, kind, who, clanId, action, json(kv));
    }

    static String json(Object... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object v = kv[i + 1];
            String k = String.valueOf(kv[i]);
            if (v instanceof Number n) o.addProperty(k, n);
            else if (v instanceof Boolean b) o.addProperty(k, b);
            else o.addProperty(k, String.valueOf(v));
        }
        return o.toString();
    }

    private void notice(Tx tx, long clanId, UUID to, String body) throws SQLException {
        daos.social().addNotice(tx, new Notice(0L, clanId, to, body, tx.now(), 0L));
    }

    private static int countRole(List<MemberRow> list, ClanRole r) {
        int n = 0;
        for (MemberRow m : list) if (m.role() == r) n++;
        return n;
    }

    private static MemberRow find(List<MemberRow> list, UUID u) {
        for (MemberRow m : list) if (m.uuid().equals(u)) return m;
        return null;
    }

    private static boolean banActive(Optional<ClanBan> b, long now) { return b.isPresent() && (b.get().until() == 0L || b.get().until() > now); }

    /** Bans and cooldowns that keep {@code uuid} out of {@code clanId}. targetView only changes the wording (inviter vs invitee). */
    private Result<Ack> restrictions(Tx tx, long clanId, UUID uuid, long now, boolean targetView) throws SQLException {
        if (banActive(daos.social().ban(tx, uuid, clanId), now) || banActive(daos.social().ban(tx, uuid, 0L), now)) {
            return Result.err(ErrorCode.NO_PERMISSION, targetView ? "target_ban" : "ban");
        }
        Optional<Cooldown> leave = daos.social().cooldown(tx, uuid, CooldownKind.LEAVE, 0L);
        if (leave.isPresent() && MembershipRules.active(leave.get().until(), now)) {
            return Result.err(ErrorCode.COOLDOWN, MembershipRules.detail(targetView ? "leave_target" : "leave", MembershipRules.remaining(leave.get().until(), now)));
        }
        Optional<Cooldown> kick = daos.social().cooldown(tx, uuid, CooldownKind.REINVITE_AFTER_KICK, clanId);
        if (kick.isPresent() && MembershipRules.active(kick.get().until(), now)) {
            return Result.err(ErrorCode.COOLDOWN, MembershipRules.detail(targetView ? "reinvite_target" : "reinvite", MembershipRules.remaining(kick.get().until(), now)));
        }
        return null;
    }

    private static Result<Ack> clanOpenForJoins(ClanRow clan) {
        if (clan.state() == ClanState.DISBANDED) return Result.err(ErrorCode.STATE_FORBIDS, "disbanded");
        if (clan.dissolveRequestedAt() > 0L) return Result.err(ErrorCode.STATE_FORBIDS, "disbanding");
        return null;
    }

    /** Inserts the member. The PK on clan_members.uuid makes a second clan impossible even across nodes. force = admin move. */
    private Result<MemberRow> joinInTx(Tx tx, ClanRow clan, UUID uuid, String name, boolean online, long now, boolean force) throws SQLException {
        if (!force) {
            Result<Ack> open = clanOpenForJoins(clan);
            if (open != null) return errOf(open);
            Result<Ack> blocked = restrictions(tx, clan.id(), uuid, now, false);
            if (blocked != null) return errOf(blocked);
            int count = daos.members().count(tx, clan.id());
            if (!MembershipRules.hasFreeSlot(count, settings.get().slots(clan.level()))) return Result.err(ErrorCode.CLAN_FULL);
        }
        PlayerRow p = daos.players().byUuid(tx, uuid).orElse(null);
        MemberRow row = new MemberRow(uuid, clan.id(), ClanRole.MEMBER, now, now, name == null ? "" : name, online, p == null ? 0L : p.playtimeS());
        if (!daos.members().insert(tx, row)) return Result.err(ErrorCode.ALREADY_IN_CLAN);
        daos.social().deleteInvites(tx, uuid);
        daos.clans().touch(tx, clan.id(), EventKind.MEMBERS);
        return Result.ok(row);
    }

    @SuppressWarnings("unchecked")
    private static <A, B> Result<B> errOf(Result<A> r) {
        Result.Err<A> e = (Result.Err<A>) r;
        return Result.err(e.code(), e.detail());
    }

    private void removeInvite(Tx tx, UUID uuid, long clanId) throws SQLException {
        List<Invite> all = daos.social().invitesFor(tx, uuid);
        daos.social().deleteInvites(tx, uuid);
        for (Invite i : all) if (i.clanId() != clanId) daos.social().putInvite(tx, i);
    }

    private ClanView minimalView(ClanRow c, int members) {
        return new ClanView(c.id(), c.name(), TagRender.EMPTY, c.state(), c.level(), c.xp(), settings.get().slots(c.level()), members,
                c.bankDep(), c.bankPrize(), c.leaderUuid(), "", c.recruiting(), c.motto(), c.streak(), Division.BRONZE, 0, 0L,
                List.of(), List.of(), c.version());
    }

    // ------------------------------------------------------------------------------------------------ invitations

    @Override
    public CompletableFuture<Result<Ack>> invite(Actor a, UUID target, String targetName) {
        return inClan(a, c -> {
            if (!MembershipRules.canInvite(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            if (target.equals(a.uuid())) return Outcome.<Ack>err(ErrorCode.CONFLICT, "self");
            Result<Ack> open = clanOpenForJoins(c.clan());
            if (open != null) return Outcome.of(open);
            if (daos.members().byUuid(c.tx(), target).isPresent()) return Outcome.<Ack>err(ErrorCode.ALREADY_IN_CLAN, "target");
            Result<Ack> blocked = restrictions(c.tx(), c.clan().id(), target, c.now(), true);
            if (blocked != null) return Outcome.of(blocked);
            if (!MembershipRules.hasFreeSlot(daos.members().count(c.tx(), c.clan().id()), settings.get().slots(c.clan().level()))) {
                return Outcome.<Ack>err(ErrorCode.CLAN_FULL);
            }
            Invite existing = daos.social().invite(c.tx(), c.clan().id(), target).orElse(null);
            if (existing != null) {
                if (existing.expiresAt() > c.now()) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_invited");
                removeInvite(c.tx(), target, c.clan().id());
            }
            daos.social().putInvite(c.tx(), new Invite(c.clan().id(), target, a.uuid(), c.now() + MembershipRules.live().inviteTtlS()));
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), c.clan().id(), "member.invite", "target", target, "name", targetName);
            String clanName = c.clan().name();
            return Outcome.ok(Ack.OK).after(() -> notifyPlayer(target, () -> MembershipMessages.text("notify.invited", "jugador", a.name(), "clan", clanName)));
        });
    }

    @Override
    public CompletableFuture<Result<ClanView>> acceptInvite(Actor a, String clanName) {
        Result<ClanView> g = gate();
        if (g != null) return done(g);
        return clanIdByName(clanName).thenCompose(idOpt -> {
            if (idOpt.isEmpty()) return done(Result.<ClanView>err(ErrorCode.NOT_FOUND, "clan"));
            long id = idOpt.get();
            CompletableFuture<Result<Object[]>> f = this.<Object[]>exec(tx -> {
                ClanRow clan = daos.clans().lockById(tx, id).orElse(null);
                if (clan == null || clan.state() == ClanState.DISBANDED) return Outcome.<Object[]>err(ErrorCode.NOT_FOUND, "clan");
                long now = tx.now();
                Invite inv = daos.social().invite(tx, id, a.uuid()).orElse(null);
                if (inv == null || inv.expiresAt() <= now) return Outcome.<Object[]>err(ErrorCode.NOT_FOUND, "invite");
                Result<MemberRow> joined = joinInTx(tx, clan, a.uuid(), a.name(), a.onlineMode(), now, false);
                if (joined instanceof Result.Err<MemberRow> e) return Outcome.<Object[]>err(e.code(), e.detail());
                auditTx(tx, ActorKind.PLAYER, a.uuid(), id, "member.join", "via", "invite", "by", inv.byUuid());
                int count = daos.members().count(tx, id);
                return Outcome.ok(new Object[] {clan, count}).refresh(id)
                        .after(() -> notifyClan(id, () -> MembershipMessages.text("notify.member_joined", "jugador", a.name())));
            });
            return f.thenApply(r -> {
                if (r instanceof Result.Err<Object[]> e) return Result.<ClanView>err(e.code(), e.detail());
                Object[] v = ((Result.Ok<Object[]>) r).value();
                ClanRow row = (ClanRow) v[0];
                int count = (Integer) v[1];
                return Result.ok(snapshot.get().clan(row.id()).orElseGet(() -> minimalView(row, count)));
            });
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> declineInvite(Actor a, String clanName) {
        Result<Ack> g = gate();
        if (g != null) return done(g);
        return clanIdByName(clanName).thenCompose(idOpt -> {
            if (idOpt.isEmpty()) return done(Result.<Ack>err(ErrorCode.NOT_FOUND, "clan"));
            long id = idOpt.get();
            return this.<Ack>exec(tx -> {
                // first statement is a plain read here (no clan lock needed: an invite row is private to the invitee)
                if (daos.social().invite(tx, id, a.uuid()).isEmpty()) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "invite");
                removeInvite(tx, a.uuid(), id);
                auditTx(tx, ActorKind.PLAYER, a.uuid(), id, "member.invite_decline");
                return Outcome.ok(Ack.OK);
            });
        });
    }

    // ------------------------------------------------------------------------------------------------ join requests

    @Override
    public CompletableFuture<Result<Ack>> requestJoin(Actor a, String clanName, String message) {
        Result<Ack> g = gate();
        if (g != null) return done(g);
        final String msg;
        if (message == null || message.isBlank()) {
            msg = "";
        } else {
            Result<String> s;
            try {
                s = TagSanitizer.freeText(message, MembershipRules.live().requestMessageMax());
            } catch (RuntimeException e) {
                return done(this.<Ack>fail(e));
            }
            if (s instanceof Result.Err<String> e) return done(Result.<Ack>err(e.code(), e.detail()));
            msg = ((Result.Ok<String>) s).value();
        }
        return clanIdByName(clanName).thenCompose(idOpt -> {
            if (idOpt.isEmpty()) return done(Result.<Ack>err(ErrorCode.NOT_FOUND, "clan"));
            long id = idOpt.get();
            return this.<Ack>exec(tx -> {
                ClanRow clan = daos.clans().lockById(tx, id).orElse(null);
                if (clan == null || clan.state() == ClanState.DISBANDED) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "clan");
                long now = tx.now();
                if (daos.members().byUuid(tx, a.uuid()).isPresent()) return Outcome.<Ack>err(ErrorCode.ALREADY_IN_CLAN);
                if (clan.recruiting() == Recruiting.CLOSED) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "closed");
                Result<Ack> open = clanOpenForJoins(clan);
                if (open != null) return Outcome.of(open);
                Result<Ack> blocked = restrictions(tx, id, a.uuid(), now, false);
                if (blocked != null) return Outcome.of(blocked);
                if (!MembershipRules.hasFreeSlot(daos.members().count(tx, id), settings.get().slots(clan.level()))) return Outcome.<Ack>err(ErrorCode.CLAN_FULL);
                if (clan.recruiting() == Recruiting.OPEN) {
                    Result<MemberRow> joined = joinInTx(tx, clan, a.uuid(), a.name(), a.onlineMode(), now, false);
                    if (joined instanceof Result.Err<MemberRow> e) return Outcome.<Ack>err(e.code(), e.detail());
                    auditTx(tx, ActorKind.PLAYER, a.uuid(), id, "member.join", "via", "open");
                    return Outcome.ok(Ack.OK).refresh(id)
                            .after(() -> notifyClan(id, () -> MembershipMessages.text("notify.member_joined", "jugador", a.name())));
                }
                for (JoinRequest r : daos.social().requestsFor(tx, id)) {
                    if (r.uuid().equals(a.uuid())) {
                        if (r.expiresAt() > now) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_requested");
                        daos.social().deleteRequest(tx, id, a.uuid());
                    }
                }
                daos.social().putRequest(tx, new JoinRequest(id, a.uuid(), msg, now + MembershipRules.live().requestTtlS()));
                auditTx(tx, ActorKind.PLAYER, a.uuid(), id, "member.request");
                List<MemberRow> staff = new ArrayList<>();
                for (MemberRow m : daos.members().byClan(tx, id)) if (MembershipRules.canAnswerRequests(m.role())) staff.add(m);
                final String shown = msg;
                return Outcome.ok(Ack.OK).after(() -> {
                    for (MemberRow m : staff) {
                        notifyPlayer(m.uuid(), () -> shown.isEmpty()
                                ? MembershipMessages.text("notify.request_received_empty", "jugador", a.name())
                                : MembershipMessages.text("notify.request_received", "jugador", a.name(), "mensaje", shown));
                    }
                });
            });
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> answerRequest(Actor a, UUID applicant, boolean accept) {
        return inClan(a, c -> {
            if (!MembershipRules.canAnswerRequests(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            JoinRequest req = null;
            for (JoinRequest r : daos.social().requestsFor(c.tx(), c.clan().id())) if (r.uuid().equals(applicant)) req = r;
            if (req == null || req.expiresAt() <= c.now()) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "request");
            daos.social().deleteRequest(c.tx(), c.clan().id(), applicant);
            String clanName = c.clan().name();
            long id = c.clan().id();
            if (!accept) {
                notice(c.tx(), id, applicant, MembershipMessages.plain("notice.request_denied", "clan", clanName));
                auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "member.request_deny", "target", applicant);
                return Outcome.ok(Ack.OK).after(() -> notifyPlayer(applicant, () -> MembershipMessages.text("notice.request_denied", "clan", clanName)));
            }
            PlayerRow p = daos.players().byUuid(c.tx(), applicant).orElse(null);
            if (p == null) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "player");
            Result<MemberRow> joined = joinInTx(c.tx(), c.clan(), applicant, p.nameCache(), p.onlineMode(), c.now(), false);
            if (joined instanceof Result.Err<MemberRow> e) return Outcome.<Ack>err(e.code(), e.detail());
            notice(c.tx(), id, applicant, MembershipMessages.plain("notice.request_accepted", "clan", clanName));
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "member.request_accept", "target", applicant);
            String name = p.nameCache();
            return Outcome.ok(Ack.OK).refresh(id).after(() -> {
                notifyPlayer(applicant, () -> MembershipMessages.text("notice.request_accepted", "clan", clanName));
                notifyClan(id, () -> MembershipMessages.text("notify.member_joined", "jugador", name));
            });
        });
    }

    // ------------------------------------------------------------------------------------------------ leave / kick / roles

    @Override
    public CompletableFuture<Result<Ack>> leave(Actor a) {
        return inClan(a, c -> {
            if (!MembershipRules.canLeave(c.role())) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "leader_leave");
            long id = c.clan().id();
            daos.members().delete(c.tx(), a.uuid());
            daos.social().putCooldown(c.tx(), new Cooldown(a.uuid(), CooldownKind.LEAVE, 0L, c.now() + MembershipRules.live().leaveCooldownS()));
            daos.clans().touch(c.tx(), id, EventKind.MEMBERS);
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "member.leave");
            return Outcome.ok(Ack.OK).refresh(id)
                    .after(() -> notifyClan(id, () -> MembershipMessages.text("notify.member_left", "jugador", a.name())));
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> kick(Actor a, UUID target) {
        return inClan(a, c -> {
            if (target.equals(a.uuid())) return Outcome.<Ack>err(ErrorCode.CONFLICT, "self");
            MemberRow t = daos.members().byUuid(c.tx(), target).orElse(null);
            if (t == null || t.clanId() != c.clan().id()) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "target");
            if (t.role() == ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "leader_target");
            if (!MembershipRules.canKick(c.role(), t.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            long id = c.clan().id();
            daos.members().delete(c.tx(), target);
            daos.social().putCooldown(c.tx(), new Cooldown(target, CooldownKind.REINVITE_AFTER_KICK, id, c.now() + MembershipRules.live().kickReinviteS()));
            daos.clans().touch(c.tx(), id, EventKind.MEMBERS);
            String clanName = c.clan().name();
            notice(c.tx(), id, target, MembershipMessages.plain("notice.kicked", "clan", clanName));
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "member.kick", "target", target, "role", t.role().name());
            String tname = t.nameCache();
            return Outcome.ok(Ack.OK).refresh(id).after(() -> {
                notifyPlayer(target, () -> MembershipMessages.text("notify.kicked", "clan", clanName));
                notifyClan(id, () -> MembershipMessages.text("notify.member_kicked", "jugador", tname, "actor", a.name()));
            });
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> promote(Actor a, UUID target) {
        return inClan(a, c -> {
            if (!MembershipRules.canManageRoles(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            List<MemberRow> all = daos.members().byClan(c.tx(), c.clan().id());
            MemberRow t = find(all, target);
            if (t == null) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "target");
            if (t.role() == ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.CONFLICT, "is_leader");
            if (t.role() == ClanRole.OFFICER) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_officer");
            if (!MembershipRules.officerSlotFree(countRole(all, ClanRole.OFFICER))) return Outcome.<Ack>err(ErrorCode.LIMIT_REACHED);
            return setRoleOutcome(c, a, t, ClanRole.OFFICER, "member.promote", "notice.promoted", "notify.promoted");
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> demote(Actor a, UUID target) {
        return inClan(a, c -> {
            if (!MembershipRules.canManageRoles(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            MemberRow t = daos.members().byUuid(c.tx(), target).orElse(null);
            if (t == null || t.clanId() != c.clan().id()) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "target");
            if (t.role() == ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.CONFLICT, "is_leader");
            if (t.role() == ClanRole.MEMBER) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_member");
            return setRoleOutcome(c, a, t, ClanRole.MEMBER, "member.demote", "notice.demoted", "notify.demoted");
        });
    }

    private Outcome<Ack> setRoleOutcome(Ctx c, Actor a, MemberRow t, ClanRole role, String action, String noticeKey, String notifyKey) throws SQLException {
        long id = c.clan().id();
        daos.members().setRole(c.tx(), t.uuid(), role);
        daos.clans().touch(c.tx(), id, EventKind.MEMBERS);
        String clanName = c.clan().name();
        notice(c.tx(), id, t.uuid(), MembershipMessages.plain(noticeKey, "clan", clanName));
        auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, action, "target", t.uuid());
        return Outcome.ok(Ack.OK).refresh(id).after(() -> notifyPlayer(t.uuid(), () -> MembershipMessages.text(notifyKey, "clan", clanName)));
    }

    // ------------------------------------------------------------------------------------------------ leadership

    @Override
    public CompletableFuture<Result<Ack>> transferLeadership(Actor a, UUID target, boolean confirmed) {
        return inClan(a, c -> {
            if (c.role() != ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            if (target.equals(a.uuid())) return Outcome.<Ack>err(ErrorCode.CONFLICT, "self");
            if (c.clan().dissolveRequestedAt() > 0L) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "disband_pending");
            List<MemberRow> all = daos.members().byClan(c.tx(), c.clan().id());
            MemberRow t = find(all, target);
            if (t == null) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "target");
            if (MembershipRules.active(c.clan().leaderXferUntil(), c.now())) {
                return Outcome.<Ack>err(ErrorCode.COOLDOWN, MembershipRules.detail("xfer", MembershipRules.remaining(c.clan().leaderXferUntil(), c.now())));
            }
            if (!confirmed) return Outcome.<Ack>err(ErrorCode.NEEDS_CONFIRMATION, t.nameCache());
            long xferUntil = c.now() + MembershipRules.live().leaderXferCooldownS();
            handoverInTx(c.tx(), c.clan(), c.me(), t, all, xferUntil, ActorKind.PLAYER, a.uuid(), "transfer");
            long id = c.clan().id();
            String clanName = c.clan().name();
            String tname = t.nameCache();
            return Outcome.ok(Ack.OK).refresh(id).after(() -> {
                notifyPlayer(target, () -> MembershipMessages.text("notify.new_leader", "clan", clanName));
                notifyClan(id, () -> MembershipMessages.text("notify.leader_changed", "jugador", tname));
            });
        });
    }

    /**
     * Swaps leader and successor inside the caller's transaction: roles, clans.leader_*, version/event, tier re-resolution with
     * newLeader=true (no inherited grace), notices to both, a pending disband is cleared, audit "leader.handover" (read back by claimLeadership).
     */
    void handoverInTx(Tx tx, ClanRow lockedClan, MemberRow oldLeader, MemberRow newLeader, List<MemberRow> all, long xferUntil,
                              ActorKind kind, UUID by, String mode) throws SQLException {
        long now = tx.now();
        int officersWithoutNew = countRole(all, ClanRole.OFFICER) - (newLeader.role() == ClanRole.OFFICER ? 1 : 0);
        ClanRole oldRole = MembershipRules.roleAfterStepDown(officersWithoutNew);
        daos.members().setRole(tx, newLeader.uuid(), ClanRole.LEADER);
        daos.members().setRole(tx, oldLeader.uuid(), oldRole);
        ClanRow edited = ClanRowEdit.of(lockedClan).leader(newLeader.uuid(), now).leaderXferUntil(xferUntil).dissolveRequestedAt(0L).build();
        if (!daos.clans().updateIfVersion(tx, edited, lockedClan.version())) throw new SQLException("clan version conflict (CONFLICT) on leader handover");
        daos.clans().touch(tx, lockedClan.id(), EventKind.MEMBERS);
        ClanRow fresh = daos.clans().lockById(tx, lockedClan.id()).orElse(edited);
        Optional<TierResolver> tr = tiers.get();
        if (tr.isPresent()) tr.get().resolveInTx(tx, fresh, true);
        String clanName = lockedClan.name();
        notice(tx, lockedClan.id(), newLeader.uuid(), MembershipMessages.plain("notice.new_leader", "clan", clanName));
        if (mode.equals("claim") || mode.equals("auto")) {
            notice(tx, lockedClan.id(), oldLeader.uuid(),
                    MembershipMessages.plain("notice.leader_inactive_you", "clan", clanName, "jugador", newLeader.nameCache()));
        } else {
            notice(tx, lockedClan.id(), oldLeader.uuid(), MembershipMessages.plain("notice.stepped_down", "clan", clanName, "rol", MembershipMessages.role(oldRole)));
        }
        auditTx(tx, kind, by, lockedClan.id(), "leader.handover", "from", oldLeader.uuid(), "to", newLeader.uuid(), "mode", mode);
    }

    @Override
    public CompletableFuture<Result<Ack>> claimLeadership(Actor a) {
        return inClan(a, c -> {
            if (c.role() == ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.CONFLICT, "is_leader");
            long id = c.clan().id();
            List<MemberRow> all = daos.members().byClan(c.tx(), id);
            MemberRow leader = find(all, c.clan().leaderUuid());
            MemberRow self = find(all, a.uuid());
            if (leader == null || self == null) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "target");
            // (b) the former leader takes the clan back within 7 days of an automatic hand-over
            AuditEntry last = lastHandover(c.tx(), id);
            if (last != null && a.uuid().toString().equals(detailString(last.detailJson(), "from"))
                    && isAutomaticMode(detailString(last.detailJson(), "mode"))
                    && c.clan().leaderUuid().toString().equals(detailString(last.detailJson(), "to"))
                    && c.clan().leaderChangedAt() <= last.at() + 1L
                    && MembershipRules.canReclaim(last.at(), c.now())) {
                handoverInTx(c.tx(), c.clan(), leader, self, all, c.clan().leaderXferUntil(), ActorKind.PLAYER, a.uuid(), "reclaim");
                return claimedOutcome(id);
            }
            // (a) the oldest eligible officer takes over an inactive leader
            if (c.role() != ClanRole.OFFICER) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            long activity = leaderActivity(c.tx(), leader);
            if (!MembershipRules.leaderInactive(activity, c.now())) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "leader_active");
            Optional<MemberRow> succ = MembershipRules.successor(all, c.now());
            if (succ.isEmpty() || !succ.get().uuid().equals(a.uuid())) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "not_oldest");
            handoverInTx(c.tx(), c.clan(), leader, self, all, c.clan().leaderXferUntil(), ActorKind.PLAYER, a.uuid(), "claim");
            return claimedOutcome(id);
        });
    }

    private Outcome<Ack> claimedOutcome(long id) {
        return Outcome.ok(Ack.OK).refresh(id);
    }

    private long leaderActivity(Tx tx, MemberRow leader) throws SQLException {
        long playerSeen = daos.players().byUuid(tx, leader.uuid()).map(PlayerRow::lastSeen).orElse(0L);
        return MembershipRules.lastActivity(leader.lastSeen(), playerSeen, leader.joinedAt());
    }

    static boolean isAutomaticMode(String mode) { return "auto".equals(mode) || "claim".equals(mode); }

    /** Newest "leader.handover" audit row (does not rely on the DAO's ordering). */
    private AuditEntry lastHandover(Tx tx, long clanId) throws SQLException {
        AuditEntry best = null;
        for (AuditEntry e : daos.audit().byClanAction(tx, clanId, "leader.handover", 5)) {
            if (!"leader.handover".equals(e.action())) continue;
            if (best == null || e.at() > best.at() || (e.at() == best.at() && e.id() > best.id())) best = e;
        }
        return best;
    }

    static String detailString(String json, String key) {
        try {
            JsonElement el = JsonParser.parseString(json);
            if (el.isJsonObject() && el.getAsJsonObject().has(key)) return el.getAsJsonObject().get(key).getAsString();
        } catch (RuntimeException ignored) { /* malformed audit detail */ }
        return "";
    }

    static long detailLong(String json, String key) {
        try { return Long.parseLong(detailString(json, key)); } catch (NumberFormatException e) { return 0L; }
    }

    // ------------------------------------------------------------------------------------------------ disband

    @Override
    public CompletableFuture<Result<Ack>> requestDisband(Actor a, boolean confirmed) {
        return inClan(a, c -> {
            if (c.role() != ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            if (c.clan().dissolveRequestedAt() > 0L) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_pending");
            if (!confirmed) return Outcome.<Ack>err(ErrorCode.NEEDS_CONFIRMATION, MembershipRules.detail("bank", c.clan().bankTotal()));
            long id = c.clan().id();
            ClanRow edited = ClanRowEdit.of(c.clan()).dissolveRequestedAt(c.now()).build();
            if (!daos.clans().updateIfVersion(c.tx(), edited, c.clan().version())) return Outcome.<Ack>err(ErrorCode.CONFLICT);
            daos.events().append(c.tx(), id, EventKind.STATE, c.clan().version() + 1L);
            String clanName = c.clan().name();
            for (MemberRow m : daos.members().byClan(c.tx(), id)) {
                if (!m.uuid().equals(a.uuid())) notice(c.tx(), id, m.uuid(), MembershipMessages.plain("notice.disband_scheduled", "clan", clanName));
            }
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "disband.request", "bank", c.clan().bankTotal(), "req", c.now());
            return Outcome.ok(Ack.OK).refresh(id).after(() -> notifyClan(id, () -> MembershipMessages.text("notify.disband_scheduled", "actor", a.name())));
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> cancelDisband(Actor a) {
        return inClan(a, c -> {
            if (!MembershipRules.canCancelDisband(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            if (c.clan().dissolveRequestedAt() <= 0L) return Outcome.<Ack>err(ErrorCode.CONFLICT, "not_pending");
            long id = c.clan().id();
            ClanRow edited = ClanRowEdit.of(c.clan()).dissolveRequestedAt(0L).build();
            if (!daos.clans().updateIfVersion(c.tx(), edited, c.clan().version())) return Outcome.<Ack>err(ErrorCode.CONFLICT);
            daos.events().append(c.tx(), id, EventKind.STATE, c.clan().version() + 1L);
            String clanName = c.clan().name();
            for (MemberRow m : daos.members().byClan(c.tx(), id)) {
                if (!m.uuid().equals(a.uuid())) notice(c.tx(), id, m.uuid(), MembershipMessages.plain("notice.disband_cancelled", "clan", clanName));
            }
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "disband.cancel", "req", c.clan().dissolveRequestedAt());
            return Outcome.ok(Ack.OK).refresh(id).after(() -> notifyClan(id, () -> MembershipMessages.text("notify.disband_cancelled", "actor", a.name())));
        });
    }

    /**
     * Second officer's confirmation (needed when the bank is above dissolveBankThreshold). It is recorded in clan_audit
     * ("disband.confirm" with the request timestamp); MembershipMaintenance executes the disband once 72 h have passed AND the confirmation exists.
     */
    @Override
    public CompletableFuture<Result<Ack>> confirmDisband(Actor a) {
        return inClan(a, c -> {
            if (c.role() != ClanRole.OFFICER) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            long req = c.clan().dissolveRequestedAt();
            if (req <= 0L) return Outcome.<Ack>err(ErrorCode.CONFLICT, "not_pending");
            if (!MembershipRules.needsSecondOfficer(c.clan().bankTotal(), settings.get().num(com.cobblegames.clans.model.SettingKeys.DISSOLVE_BANK_THRESHOLD))) {
                return Outcome.<Ack>err(ErrorCode.CONFLICT, "not_needed");
            }
            if (hasSecondConfirmation(c.tx(), c.clan().id(), req)) return Outcome.<Ack>err(ErrorCode.CONFLICT, "already_confirmed");
            long id = c.clan().id();
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "disband.confirm", "req", req, "by", a.uuid());
            return Outcome.<Ack>ok(Ack.OK).after(() -> notifyClan(id, () -> MembershipMessages.text("notify.disband_confirmed", "actor", a.name())));
        });
    }

    boolean hasSecondConfirmation(Tx tx, long clanId, long requestedAt) throws SQLException {
        for (AuditEntry e : daos.audit().byClanAction(tx, clanId, "disband.confirm", 20)) {
            if ("disband.confirm".equals(e.action()) && detailLong(e.detailJson(), "req") == requestedAt) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------------ motto / recruiting

    @Override
    public CompletableFuture<Result<Ack>> setMotto(Actor a, String motto) {
        final String clean;
        if (motto == null || motto.isBlank()) {
            clean = "";
        } else {
            Result<String> s;
            try {
                s = TagSanitizer.freeText(motto, MembershipRules.live().mottoMax());
            } catch (RuntimeException e) {
                return done(this.<Ack>fail(e));
            }
            if (s instanceof Result.Err<String> e) return done(Result.<Ack>err(e.code(), e.detail()));
            clean = ((Result.Ok<String>) s).value();
        }
        return inClan(a, c -> {
            if (!MembershipRules.canEditMottoAndRecruiting(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            long id = c.clan().id();
            ClanRow edited = ClanRowEdit.of(c.clan()).motto(clean).build();
            if (!daos.clans().updateIfVersion(c.tx(), edited, c.clan().version())) return Outcome.<Ack>err(ErrorCode.CONFLICT);
            daos.events().append(c.tx(), id, EventKind.CLAN, c.clan().version() + 1L);
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "clan.motto", "motto", clean);
            return Outcome.ok(Ack.OK).refresh(id);
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> setRecruiting(Actor a, Recruiting r) {
        return inClan(a, c -> {
            if (!MembershipRules.canEditMottoAndRecruiting(c.role())) return Outcome.<Ack>err(ErrorCode.NO_PERMISSION);
            long id = c.clan().id();
            ClanRow edited = ClanRowEdit.of(c.clan()).recruiting(r).build();
            if (!daos.clans().updateIfVersion(c.tx(), edited, c.clan().version())) return Outcome.<Ack>err(ErrorCode.CONFLICT);
            daos.events().append(c.tx(), id, EventKind.CLAN, c.clan().version() + 1L);
            auditTx(c.tx(), ActorKind.PLAYER, a.uuid(), id, "clan.recruiting", "mode", r.name());
            return Outcome.ok(Ack.OK).refresh(id);
        });
    }


    // ------------------------------------------------------------------------------------------------ MembershipQueries (reads)

    @Override
    public CompletableFuture<List<InviteInfo>> invitesOf(UUID player) {
        return db.read(tx -> {
            long now = tx.now();
            List<InviteInfo> out = new ArrayList<>();
            for (Invite i : daos.social().invitesFor(tx, player)) {
                if (i.expiresAt() <= now) continue;
                String name = snapshot.get().clan(i.clanId()).map(ClanView::name).orElse(null);
                if (name == null) {
                    ClanRow row = daos.clans().byId(tx, i.clanId()).orElse(null);
                    if (row == null || row.state() == ClanState.DISBANDED) continue;
                    name = row.name();
                }
                out.add(new InviteInfo(i.clanId(), name, i.expiresAt() - now));
            }
            return out;
        }).exceptionally(e -> List.of());
    }

    @Override
    public CompletableFuture<Result<List<RequestInfo>>> requestsOf(UUID officer) {
        return db.read(tx -> {
            MemberRow me = daos.members().byUuid(tx, officer).orElse(null);
            if (me == null) return Result.<List<RequestInfo>>err(ErrorCode.NOT_IN_CLAN);
            if (!MembershipRules.canAnswerRequests(me.role())) return Result.<List<RequestInfo>>err(ErrorCode.NO_PERMISSION);
            long now = tx.now();
            List<RequestInfo> out = new ArrayList<>();
            for (JoinRequest r : daos.social().requestsFor(tx, me.clanId())) {
                if (r.expiresAt() <= now) continue;
                String name = daos.players().byUuid(tx, r.uuid()).map(PlayerRow::nameCache).orElse("?");
                out.add(new RequestInfo(r.uuid(), name, r.message(), r.expiresAt() - now));
            }
            return Result.ok(out);
        }).exceptionally(e -> this.<List<RequestInfo>>fail(e));
    }

    @Override
    public CompletableFuture<Optional<MemberRow>> findMemberByName(String name) {
        return db.read(tx -> {
            for (MemberRow m : daos.members().all(tx)) if (m.nameCache().equalsIgnoreCase(name)) return Optional.of(m);
            return Optional.<MemberRow>empty();
        }).exceptionally(e -> Optional.empty());
    }

    @Override
    public CompletableFuture<List<MemberRow>> members(long clanId) {
        return db.read(tx -> daos.members().byClan(tx, clanId)).exceptionally(e -> List.of());
    }

    // ------------------------------------------------------------------------------------------------ admin

    /**
     * Staff move. clanId 0 = remove the player from his clan (no cooldown); role LEADER makes him the leader of clanId (the old leader steps
     * down). Bypasses slots, bans, cooldowns and pending-disband checks; still respects the 3-officer cap and the single-clan PK.
     * A leader of another clan cannot be moved (use leader first). Clans are locked in ascending id order (no deadlock between two moves).
     */
    @Override
    public CompletableFuture<Result<Ack>> adminForceMove(Actor admin, UUID target, long clanId, ClanRole role) {
        if (!admin.staff()) return done(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        Result<Ack> g = gate();
        if (g != null) return done(g);
        // The source clan comes from the DB (never the snapshot) and a read error propagates instead of reading as "not in a clan".
        CompletableFuture<Optional<Long>> curRead;
        try {
            curRead = db.read(tx -> daos.members().byUuid(tx, target).map(MemberRow::clanId));
        } catch (RuntimeException e) {
            return done(this.<Ack>fail(e));
        }
        return curRead.thenCompose(curOpt -> {
            long cur = curOpt.orElse(0L);
            if (clanId == 0L && cur == 0L) return done(Result.<Ack>err(ErrorCode.NOT_IN_CLAN));
            return this.<Ack>exec(tx -> {
                long lo = Math.min(cur == 0L ? Long.MAX_VALUE : cur, clanId == 0L ? Long.MAX_VALUE : clanId);
                long hi = Math.max(cur, clanId);
                ClanRow loRow = null, hiRow = null;
                if (lo != Long.MAX_VALUE) loRow = daos.clans().lockById(tx, lo).orElse(null);
                if (hi != lo && hi != 0L) hiRow = daos.clans().lockById(tx, hi).orElse(null);
                ClanRow curRow = cur == 0L ? null : (cur == lo ? loRow : hiRow);
                ClanRow dstRow = clanId == 0L ? null : (clanId == lo ? loRow : hiRow);
                if (cur != 0L && curRow == null) return Outcome.<Ack>err(ErrorCode.CONFLICT);
                long now = tx.now();
                MemberRow existing = daos.members().byUuid(tx, target).orElse(null);
                // Membership moved between the pre-read and the locks (join on another node): answer CONFLICT, never act on a stale source clan.
                if ((existing == null ? 0L : existing.clanId()) != cur) return Outcome.<Ack>err(ErrorCode.CONFLICT);
                if (clanId != 0L && (dstRow == null || dstRow.state() == ClanState.DISBANDED)) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "clan");
                PlayerRow p = daos.players().byUuid(tx, target).orElse(null);
                String name = existing != null ? existing.nameCache() : (p != null ? p.nameCache() : "");
                boolean online = existing != null ? existing.onlineMode() : (p == null || p.onlineMode());
                if (existing == null && p == null) return Outcome.<Ack>err(ErrorCode.NOT_FOUND, "player");

                Outcome<Ack> out;
                if (existing != null && curRow != null && existing.role() == ClanRole.LEADER && (clanId == 0L || clanId != curRow.id())) {
                    return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "leader_moves");
                }
                if (clanId == 0L) {
                    daos.members().delete(tx, target);
                    daos.clans().touch(tx, curRow.id(), EventKind.MEMBERS);
                    notice(tx, curRow.id(), target, MembershipMessages.plain("notice.forced_remove", "clan", curRow.name()));
                    auditTx(tx, ActorKind.ADMIN, admin.uuid(), curRow.id(), "admin.member_remove", "target", target);
                    final ClanRow cr = curRow;
                    return Outcome.ok(Ack.OK).refresh(cr.id())
                            .after(() -> notifyPlayer(target, () -> MembershipMessages.text("notify.forced_remove", "clan", cr.name())));
                }
                // joining / changing role in dstRow
                List<MemberRow> dstMembers = daos.members().byClan(tx, dstRow.id());
                boolean alreadyThere = existing != null && existing.clanId() == dstRow.id();
                if (role == ClanRole.OFFICER && !(alreadyThere && existing.role() == ClanRole.OFFICER)
                        && !MembershipRules.officerSlotFree(countRole(dstMembers, ClanRole.OFFICER))) {
                    return Outcome.<Ack>err(ErrorCode.LIMIT_REACHED);
                }
                if (alreadyThere) {
                    if (existing.role() == role) return Outcome.<Ack>err(ErrorCode.CONFLICT, "same_clan");
                    if (existing.role() == ClanRole.LEADER) return Outcome.<Ack>err(ErrorCode.STATE_FORBIDS, "leader_target");
                } else {
                    if (existing != null) {
                        daos.members().delete(tx, target);
                        daos.clans().touch(tx, curRow.id(), EventKind.MEMBERS);
                    }
                    MemberRow row = new MemberRow(target, dstRow.id(), ClanRole.MEMBER, now, now, name, online, p == null ? 0L : p.playtimeS());
                    if (!daos.members().insert(tx, row)) return Outcome.<Ack>err(ErrorCode.ALREADY_IN_CLAN);
                    daos.social().deleteInvites(tx, target);
                    dstMembers = daos.members().byClan(tx, dstRow.id());
                }
                MemberRow t = find(dstMembers, target);
                if (role == ClanRole.OFFICER && t.role() != ClanRole.OFFICER) {
                    daos.members().setRole(tx, target, ClanRole.OFFICER);
                } else if (role == ClanRole.MEMBER && t.role() == ClanRole.OFFICER) {
                    daos.members().setRole(tx, target, ClanRole.MEMBER);
                } else if (role == ClanRole.LEADER && t.role() != ClanRole.LEADER) {
                    MemberRow oldLeader = find(dstMembers, dstRow.leaderUuid());
                    if (oldLeader == null) {
                        // leaderless clan (should not happen): just promote
                        daos.members().setRole(tx, target, ClanRole.LEADER);
                        ClanRow edited = ClanRowEdit.of(dstRow).leader(target, now).build();
                        if (!daos.clans().updateIfVersion(tx, edited, dstRow.version())) throw new SQLException("clan version conflict");
                        daos.clans().touch(tx, dstRow.id(), EventKind.MEMBERS);
                        ClanRow fresh = daos.clans().lockById(tx, dstRow.id()).orElse(edited);
                        Optional<TierResolver> tr = tiers.get();
                        if (tr.isPresent()) tr.get().resolveInTx(tx, fresh, true);
                    } else {
                        handoverInTx(tx, dstRow, oldLeader, t, dstMembers, dstRow.leaderXferUntil(), ActorKind.ADMIN, admin.uuid(), "admin");
                    }
                }
                daos.clans().touch(tx, dstRow.id(), EventKind.MEMBERS);
                notice(tx, dstRow.id(), target, MembershipMessages.plain("notice.forced_move", "clan", dstRow.name()));
                auditTx(tx, ActorKind.ADMIN, admin.uuid(), dstRow.id(), "admin.member_move", "target", target, "role", role.name(), "from", cur);
                final ClanRow dr = dstRow;
                out = Outcome.ok(Ack.OK).refresh(dr.id());
                if (curRow != null && curRow.id() != dr.id()) out.refresh(curRow.id());
                return out.after(() -> notifyPlayer(target, () -> MembershipMessages.text("notify.forced_move", "clan", dr.name())));
            });
        }).exceptionally(e -> this.<Ack>fail(e));
    }

    /** Exposed for DefaultMembershipMaintenance (same package). */
    DisbandService disbandService() { return disband; }
}
