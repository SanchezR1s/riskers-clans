package com.cobblegames.clans.membership;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.NameReservation;
import com.cobblegames.clans.model.Notice;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.tag.TagSanitizer;
import com.cobblegames.clans.sync.SyncService;

import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.mission.MissionSeeding;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.week.MissionGenerator;
import com.cobblegames.clans.week.RankingMath;
import com.cobblegames.clans.week.WeekCalendar;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Soft disband (design 6.9): members released, state DISBANDED, name and tag reserved 30 days (clan row itself is kept 90 days and is
 * restorable). Used by ClanService.confirmDisband via MembershipMaintenance, by tax S5, and by the admin restore.
 */
public final class DefaultDisbandService implements DisbandService {
    private final Database db;
    private final Daos daos;
    private final SyncService sync;
    private final AuditLog audit;
    private final ConfigManager config;
    /** Optional: only used to seed the restored clan's missions for the open week (null in unit tests). */
    private final ServiceRegistry services;

    public DefaultDisbandService(Database db, Daos daos, SyncService sync, AuditLog audit, ConfigManager config) {
        this(db, daos, sync, audit, config, null);
    }

    public DefaultDisbandService(Database db, Daos daos, SyncService sync, AuditLog audit, ConfigManager config, ServiceRegistry services) {
        this.db = db; this.daos = daos; this.sync = sync; this.audit = audit; this.config = config; this.services = services;
    }

    /**
     * In the caller's transaction, clan row already locked. reason is a short machine key (leader | unpaid | admin | system);
     * every former member gets a login notice. The caller refreshes the snapshot after the commit.
     */
    @Override
    public void disbandInTx(Tx tx, ClanRow lockedClan, String reason) throws SQLException {
        if (lockedClan.state() == ClanState.DISBANDED) return;
        long now = tx.now();
        long id = lockedClan.id();
        String why = MembershipMessages.plain(MembershipMessages.has("reason." + reason) ? "reason." + reason : "reason.system");
        List<MemberRow> members = daos.members().byClan(tx, id);
        for (MemberRow m : members) {
            daos.members().delete(tx, m.uuid());
            daos.social().addNotice(tx, new Notice(0L, id, m.uuid(), MembershipMessages.plain("notice.disbanded", "clan", lockedClan.name(), "motivo", why), now, 0L));
        }
        ClanRow edited = ClanRowEdit.of(lockedClan).disbanded(now).build();
        if (!daos.clans().updateIfVersion(tx, edited, lockedClan.version())) throw new SQLException("clan version conflict (CONFLICT) while disbanding " + id);
        daos.clans().touch(tx, id, EventKind.STATE);
        daos.clans().touch(tx, id, EventKind.MEMBERS);
        // The DISBANDED row keeps name_key/tag_key (UNIQUE) for NAME_RESERVATION_S = the 30-day reservation; the maintenance tick frees them after that.
        // Owner ruling 10-24 (round 4): no cooldown to found a new clan after disbanding; MembershipRules.live().createAfterDisbandS() > 0 re-enables it.
        if (!"admin".equals(reason) && MembershipRules.live().createAfterDisbandS() > 0) {
            daos.social().putCooldown(tx, new com.cobblegames.clans.model.Cooldown(lockedClan.leaderUuid(),
                    com.cobblegames.clans.model.CooldownKind.CREATE_AFTER_DISBAND, 0L, now + MembershipRules.live().createAfterDisbandS()));
        }
        JsonObject detail = new JsonObject();
        detail.addProperty("reason", reason == null ? "system" : reason);
        detail.addProperty("members", members.size());
        detail.addProperty("bank", lockedClan.bankTotal());
        // The roster travels in the audit row so an admin restore can bring the members back (clan_members rows are deleted above).
        JsonArray roster = new JsonArray();
        for (MemberRow m : members) {
            JsonObject o = new JsonObject();
            o.addProperty("uuid", m.uuid().toString());
            o.addProperty("role", m.role().name());
            o.addProperty("joinedAt", m.joinedAt());
            o.addProperty("name", m.nameCache() == null ? "" : m.nameCache());
            o.addProperty("online", m.onlineMode());
            roster.add(o);
        }
        detail.add("roster", roster);
        audit.appendInTx(tx, ActorKind.SYSTEM, MembershipRules.SYSTEM, id, "clan.disband", detail.toString());
    }

    /**
     * Admin restore within the retention window: ACTIVE again, counters of unpaid weeks cleared, the former leader re-inserted as LEADER
     * when he is free (otherwise CONFLICT "leader_busy": use /clanadmin miembro to place a leader first). Members must be re-invited.
     */
    @Override
    public CompletableFuture<Result<Ack>> restore(Actor admin, long clanId) {
        if (!admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        CompletableFuture<Result<Ack>> f;
        try {
            f = db.tx(tx -> {
                ClanRow clan = daos.clans().lockById(tx, clanId).orElse(null);
                if (clan == null) return Result.<Ack>err(ErrorCode.NOT_FOUND, "clan");
                if (clan.state() != ClanState.DISBANDED) return Result.<Ack>err(ErrorCode.CONFLICT, "not_disbanded");
                long now = tx.now();
                if (daos.members().byUuid(tx, clan.leaderUuid()).isPresent()) return Result.<Ack>err(ErrorCode.CONFLICT, "leader_busy");
                // Past the 30-day reservation the keys were freed (name_key/tag_key = "~id"): re-derive them from the display name and tag text
                // and claim them in THIS transaction (reservation insert + UNIQUE columns). Taken = refuse and roll everything back.
                String claimName = clan.nameKey(), claimTag = clan.tagKey();
                if (clan.nameKey().startsWith(MembershipRules.RELEASED_KEY_PREFIX)) {
                    claimName = TagSanitizer.skeleton(clan.name());
                    claimTag = TagSanitizer.skeleton(clan.tagText());
                    if (claimName.isEmpty() || claimTag.isEmpty()
                            || !daos.reservations().reserve(tx, new NameReservation(claimName, claimTag, clanId, admin.uuid(), now + 60L))) {
                        throw new RestoreRefused("name_released");
                    }
                }
                PlayerRow p = daos.players().byUuid(tx, clan.leaderUuid()).orElse(null);
                MemberRow leader = new MemberRow(clan.leaderUuid(), clanId, ClanRole.LEADER, now, now, p == null ? "" : p.nameCache(),
                        p == null || p.onlineMode(), p == null ? 0L : p.playtimeS());
                if (!daos.members().insert(tx, leader)) throw new RestoreRefused("leader_busy");
                ClanRow edited = ClanRowEdit.of(clan).restored().keys(claimName, claimTag).build();
                boolean updated;
                try {
                    updated = daos.clans().updateIfVersion(tx, edited, clan.version());
                } catch (SQLException dup) {
                    if (isDuplicate(dup)) throw new RestoreRefused("name_released");
                    throw dup;
                }
                if (!updated) throw new RestoreRefused(null);
                int back = restoreRoster(tx, clanId, clan.leaderUuid(), now);
                openCurrentWeek(tx, clanId, now);
                daos.clans().touch(tx, clanId, EventKind.STATE);
                daos.clans().touch(tx, clanId, EventKind.MEMBERS);
                daos.reservations().release(tx, clanId);
                audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), clanId, "clan.restore",
                        DefaultClanService.json("leader", clan.leaderUuid(), "members", back + 1));
                return Result.<Ack>ok(Ack.OK);
            });
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(fail(e));
        }
        return f.thenCompose(r -> r.isOk() ? sync.refreshClans(List.of(clanId)).<Result<Ack>>handle((v, e) -> r) : CompletableFuture.completedFuture(r))
                .exceptionally(this::fail);
    }

    /**
     * Re-inserts the members recorded by the newest clan.disband audit row (the leader was already placed). A member who joined another clan
     * in the meantime is skipped. Rows without a roster (disbands before this fix) restore the leader only. @return members brought back.
     */
    private int restoreRoster(Tx tx, long clanId, UUID leader, long now) throws SQLException {
        List<AuditEntry> rows = daos.audit().byClanAction(tx, clanId, "clan.disband", 1);
        if (rows.isEmpty()) return 0;
        int back = 0;
        try {
            JsonElement el = JsonParser.parseString(rows.get(0).detailJson());
            if (!el.isJsonObject() || !el.getAsJsonObject().has("roster")) return 0;
            for (JsonElement e : el.getAsJsonObject().getAsJsonArray("roster")) {
                JsonObject o = e.getAsJsonObject();
                UUID uuid = UUID.fromString(o.get("uuid").getAsString());
                if (uuid.equals(leader)) continue;
                ClanRole role = ClanRole.valueOf(o.get("role").getAsString());
                if (role == ClanRole.LEADER) role = ClanRole.MEMBER;       // a clan has exactly one leader: the stored one
                PlayerRow p = daos.players().byUuid(tx, uuid).orElse(null);
                String name = p != null && !p.nameCache().isEmpty() ? p.nameCache() : o.has("name") ? o.get("name").getAsString() : "";
                boolean online = p != null ? p.onlineMode() : !o.has("online") || o.get("online").getAsBoolean();
                long joined = o.has("joinedAt") ? o.get("joinedAt").getAsLong() : now;
                if (daos.members().insert(tx, new MemberRow(uuid, clanId, role, joined, now, name, online, p == null ? 0L : p.playtimeS()))) back++;
            }
        } catch (RuntimeException bad) {
            ClansMod.LOGGER.warn("[RiskersClans] restaurar clan {}: plantilla ilegible en la auditoria ({}), solo vuelve el lider", clanId, bad.toString());
        }
        return back;
    }

    /**
     * Gives the restored clan the rows of the OPEN week: its clan_week_clan row (division, member snapshot, tax_due 0) and, when the mission
     * module is loaded, the missions. Without them mission events of the restored clan were dropped until the next weekly close reseeded it.
     */
    private void openCurrentWeek(Tx tx, long clanId, long now) throws SQLException {
        int week = new WeekCalendar(zone()).weekIdOf(now);
        ClanRow fresh = daos.clans().byId(tx, clanId).orElse(null);
        if (fresh == null) return;
        if (daos.weeks().clanWeek(tx, week, clanId).isEmpty()) {
            daos.weeks().upsertClanWeek(tx, new ClanWeekRow(week, clanId, RankingMath.effectiveDivision(fresh.level(), 0),
                    daos.members().count(tx, clanId), 0L, 0.0, 0, 0L, "{}"));
        }
        if (services != null) {
            Optional<MissionGenerator> gen = services.find(MissionGenerator.class);
            Optional<MissionPool> pool = services.find(MissionPool.class);
            if (gen.isPresent() && pool.isPresent()) MissionSeeding.seed(tx, daos, gen.get(), pool.get(), clanId, week);
        }
    }

    private java.time.ZoneId zone() {
        try { return java.time.ZoneId.of(config.current().timezone); } catch (RuntimeException e) { return java.time.ZoneId.of("America/Santiago"); }
    }

    /** Rolls the restore transaction back (a half-claimed reservation vanishes with it) and carries the refusal. */
    private static final class RestoreRefused extends SQLException {
        final String detail;
        RestoreRefused(String detail) { super("restore refused: " + detail, "RSTRF"); this.detail = detail; }
    }

    private static boolean isDuplicate(SQLException e) {
        for (SQLException c = e; c != null; c = c.getNextException()) {
            if (c.getErrorCode() == 1062 || "23505".equals(c.getSQLState()) || "23000".equals(c.getSQLState())) return true;
        }
        return e.getCause() instanceof SQLException se && se != e && isDuplicate(se);
    }

    private Result<Ack> fail(Throwable e) {
        Throwable c = e;
        while (c instanceof CompletionException && c.getCause() != null) c = c.getCause();
        if (c instanceof RestoreRefused rr) {
            return rr.detail == null ? Result.<Ack>err(ErrorCode.CONFLICT) : Result.<Ack>err(ErrorCode.CONFLICT, rr.detail);
        }
        if (Database.isUnavailable(c)) return Result.err(ErrorCode.MAINTENANCE);
        ClansMod.LOGGER.warn("[RiskersClans] disband/restore: {}", c.toString());
        return Result.err(ErrorCode.INTERNAL);
    }
}
