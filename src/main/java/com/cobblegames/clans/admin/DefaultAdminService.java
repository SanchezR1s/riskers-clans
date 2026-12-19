package com.cobblegames.clans.admin;

import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SyncService;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Staff operations behind /clanadmin that no other module owns. Every method is one DB-thread transaction that locks what it changes,
 * writes an audit row in the same commit, and (for clan rows) refreshes the local snapshot before completing. Never called on the server thread
 * with a blocking wait: commands consume the returned futures through MainThread.apply.
 */
public final class DefaultAdminService implements AdminService {
    /** Every table column that holds a player uuid (migrateUuid). Table, column. */
    private static final String[][] UUID_COLUMNS = {
            {"clans", "leader_uuid"}, {"clan_members", "uuid"}, {"clan_players", "uuid"}, {"clan_cooldowns", "uuid"},
            {"clan_invites", "uuid"}, {"clan_invites", "by_uuid"}, {"clan_requests", "uuid"}, {"clan_ledger", "uuid"},
            {"clan_week_member", "uuid"}, {"clan_prizes", "uuid"}, {"clan_notices", "uuid"}, {"clan_bans", "uuid"}
    };

    private final Database db;
    private final Daos daos;
    private final AuditLog audit;
    private final SyncService sync;
    private final ConfigManager config;

    public DefaultAdminService(Database db, Daos daos, AuditLog audit, SyncService sync, ConfigManager config) {
        this.db = db;
        this.daos = daos;
        this.audit = audit;
        this.sync = sync;
        this.config = config;
    }

    /** Display nodes (and readOnly) must answer NODE_READ_ONLY instead of running a write the DB grants would refuse. */
    private boolean cannotWrite() {
        var cfg = config.current();
        return cfg != null && (cfg.readOnly || !cfg.nodeMode.allowsWrites);
    }

    @Override
    public CompletableFuture<Result<Ack>> setState(Actor admin, long clanId, ClanState state, String reason) {
        if (!admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        if (cannotWrite()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NODE_READ_ONLY));
        if (state == ClanState.DISBANDED) return CompletableFuture.completedFuture(Result.err(ErrorCode.STATE_FORBIDS, "use_disband"));
        return db.tx(tx -> {
            Optional<ClanRow> opt = daos.clans().lockById(tx, clanId);
            if (opt.isEmpty()) return Result.<Ack>err(ErrorCode.NOT_FOUND, "clan");
            ClanRow c = opt.get();
            ClanRow next = withState(c, state, tx.now());
            if (!daos.clans().updateIfVersion(tx, next, c.version())) return Result.<Ack>err(ErrorCode.CONFLICT);
            daos.clans().touch(tx, clanId, EventKind.STATE);
            audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), clanId, "admin.state",
                    "{\"from\":\"" + c.state() + "\",\"to\":\"" + state + "\",\"reason\":" + quote(reason) + "}");
            return Result.<Ack>ok(Ack.OK);
        }).thenCompose(r -> refreshIfOk(r, clanId)).exceptionally(this::fail);
    }

    @Override
    public CompletableFuture<Result<Ack>> setSetting(Actor admin, String key, String value) {
        if (!admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        if (cannotWrite()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NODE_READ_ONLY));
        if (key == null || key.isBlank() || key.length() > 64 || value == null || value.length() > 2000) {
            return CompletableFuture.completedFuture(Result.err(ErrorCode.INVALID_NAME, "setting"));
        }
        return db.tx(tx -> {
            // F4: unknown key / out-of-range value / wrong csv length are refused (the command layer prints the Spanish reason)
            com.cobblegames.clans.config.ClanSettings cur = new com.cobblegames.clans.config.ClanSettings(rowsToMap(daos.settings().all(tx)));
            if (com.cobblegames.clans.config.SettingSpecs.validate(key, value, cur) != null) return Result.<Ack>err(ErrorCode.INVALID_NAME, "setting");
            if (CLOSE_SENSITIVE.contains(key)) {
                try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_weeks WHERE status=?")) {
                    ps.setString(1, "SEALED");
                    try (var rs = ps.executeQuery()) { if (rs.next() && rs.getLong(1) > 0) return Result.<Ack>err(ErrorCode.STATE_FORBIDS, "week_closing"); }
                }
            }
            if ("xpLiveEnabled".equals(key) && Boolean.parseBoolean(value.trim())) {
                // never turn the real-time XP on while a close is running (the seal fence relies on the week being OPEN or CLOSED)
                try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_weeks WHERE status=?")) {
                    ps.setString(1, "SEALED");
                    try (var rs = ps.executeQuery()) { if (rs.next() && rs.getLong(1) > 0) return Result.<Ack>err(ErrorCode.STATE_FORBIDS, "week_closing"); }
                }
            }
            daos.settings().set(tx, key, value);
            audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), 0L, "admin.setting", "{\"key\":" + quote(key) + ",\"value\":" + quote(value) + "}");
            return Result.<Ack>ok(Ack.OK);
        }).exceptionally(this::fail);
    }

    /** Settings that change the weekly ranking or the close instant: refused while a week is sealed but not yet closed. */
    static final java.util.Set<String> CLOSE_SENSITIVE = java.util.Set.of("rankMemberCap", "rankNormalizeN", "weekCloseDelayMinutes");

    private static java.util.Map<String, String> rowsToMap(java.util.List<com.cobblegames.clans.model.SettingRow> rows) {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (var r : rows) m.put(r.key(), r.value());
        return m;
    }

    @Override
    public CompletableFuture<Result<Ack>> killSwitch(Actor admin, boolean frozenAll) {
        return setSetting(admin, SettingKeys.FROZEN_ALL, Boolean.toString(frozenAll));
    }

    @Override
    public CompletableFuture<List<NodeRow>> nodes() {
        return db.read(tx -> daos.nodes().all(tx));
    }

    @Override
    public CompletableFuture<List<LedgerEntry>> pendingLedger(int limit) {
        return db.read(tx -> daos.ledger().needsReview(tx, Math.max(1, Math.min(limit, 100))));
    }

    @Override
    public CompletableFuture<Result<Ack>> migrateUuid(Actor admin, UUID oldUuid, UUID newUuid) {
        if (!admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        if (cannotWrite()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NODE_READ_ONLY));
        if (oldUuid.equals(newUuid)) return CompletableFuture.completedFuture(Result.err(ErrorCode.CONFLICT, "self"));
        return db.tx(tx -> {
            long clanId = 0L;
            try (PreparedStatement ps = tx.conn().prepareStatement("SELECT clan_id FROM clan_members WHERE uuid=?")) {
                ps.setString(1, oldUuid.toString());
                try (var rs = ps.executeQuery()) { if (rs.next()) clanId = rs.getLong(1); }
            }
            if (clanId != 0L) daos.clans().lockById(tx, clanId);
            int changed = 0;
            for (String[] tc : UUID_COLUMNS) {
                try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE " + tc[0] + " SET " + tc[1] + "=? WHERE " + tc[1] + "=?")) {
                    ps.setString(1, newUuid.toString());
                    ps.setString(2, oldUuid.toString());
                    changed += ps.executeUpdate();
                } catch (SQLException e) {
                    // a duplicate key means the new uuid already has a row: nothing is moved (the transaction rolls back)
                    if (e.getErrorCode() == 1062 || "23505".equals(e.getSQLState())) return new Moved(Result.<Ack>err(ErrorCode.CONFLICT, "uuid_exists"), 0L);
                    throw e;
                }
            }
            if (changed == 0) return new Moved(Result.<Ack>err(ErrorCode.NOT_FOUND, "player"), 0L);
            if (clanId != 0L) daos.clans().touch(tx, clanId, EventKind.MEMBERS);
            audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), clanId, "admin.uuid_migrate", "{\"from\":\"" + oldUuid + "\",\"to\":\"" + newUuid + "\"}");
            return new Moved(Result.<Ack>ok(Ack.OK), clanId);
        }).thenCompose(m -> m.clanId() == 0L ? CompletableFuture.completedFuture(m.result()) : refreshIfOk(m.result(), m.clanId()))
                .exceptionally(this::fail);
    }

    private record Moved(Result<Ack> result, long clanId) {}

    @Override
    public CompletableFuture<Result<Ack>> reloadAll(Actor admin) {
        if (!admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION, "staff"));
        if (cannotWrite()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NODE_READ_ONLY));
        String token = UUID.randomUUID().toString().substring(0, 18) + "-" + System.currentTimeMillis() / 1000L;
        return db.tx(tx -> {
            daos.nodes().requestReload(tx, token);
            config.noteOwnReloadToken(token);
            audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), 0L, "admin.reload_all", "{\"token\":\"" + token + "\"}");
            return Result.<Ack>ok(Ack.OK);
        }).exceptionally(this::fail);
    }

    @Override
    public CompletableFuture<List<String>> reloadConfig() {
        // ConfigManager.reload reads files: it must run on the DB executor (never the server thread)
        return db.executor().submit(config::reload);
    }

    @Override
    public CompletableFuture<List<String>> messagePreview(String key) {
        return db.executor().submit(() -> com.cobblegames.clans.membership.MembershipMessages.preview(key));
    }

    @Override
    public CompletableFuture<List<String>> messagesMissing() {
        return db.executor().submit(com.cobblegames.clans.membership.MembershipMessages::missingReport);
    }

    @Override
    public CompletableFuture<List<String>> catalogDiff() {
        return db.executor().submit(() -> {
            List<String> out = new java.util.ArrayList<>();
            try {
                var disk = com.cobblegames.clans.config.LayeredJson.readFile(config.dir().resolve(com.cobblegames.clans.membership.MembershipMessages.FILE));
                var bundled = com.cobblegames.clans.membership.MembershipMessages.bundled();
                List<String> unknown = new java.util.ArrayList<>(), over = new java.util.ArrayList<>();
                for (var e : disk.entrySet()) {
                    if (com.cobblegames.clans.config.LayeredJson.isMeta(e.getKey())) continue;
                    if (!bundled.containsKey(e.getKey())) unknown.add(e.getKey());
                    else if (!e.getValue().isJsonPrimitive() || !bundled.get(e.getKey()).equals(e.getValue().getAsString())) over.add(e.getKey());
                }
                out.add("messages_es.json: " + over.size() + " claves tuyas sobreescriben el jar (si el jar las mejora, borralas para recibirlo)" + (over.isEmpty() ? "" : " -> " + String.join(", ", over.subList(0, Math.min(20, over.size())))));
                if (!unknown.isEmpty()) out.add("messages_es.json: " + unknown.size() + " claves que el jar no usa -> " + String.join(", ", unknown.subList(0, Math.min(20, unknown.size()))));
            } catch (Exception e) {
                out.add("messages_es.json: " + e.getMessage());
            }
            try {
                var disk = com.cobblegames.clans.config.LayeredJson.readFile(config.dir().resolve(com.cobblegames.clans.command.MenusConfig.FILE));
                var defs = com.cobblegames.clans.command.MenusConfig.defaults().toJson();
                List<String> unknown = com.cobblegames.clans.config.LayeredJson.unknownKeys(defs, disk);
                unknown.removeIf(k -> k.startsWith("menus.") || k.startsWith("extra.")); // free-form maps
                out.add("menus.json: " + unknown.size() + " claves que el jar no conoce" + (unknown.isEmpty() ? "" : " -> " + String.join(", ", unknown))
                        + "; claves tuyas: " + disk.keySet().stream().filter(k -> !com.cobblegames.clans.config.LayeredJson.isMeta(k)).toList());
            } catch (Exception e) {
                out.add("menus.json: " + e.getMessage());
            }
            return out;
        });
    }

    // ------------------------------------------------------------------------------------------------

    private CompletableFuture<Result<Ack>> refreshIfOk(Result<Ack> r, long clanId) {
        if (r instanceof Result.Ok<Ack>) return sync.refreshClans(List.of(clanId)).thenApply(v -> r);
        return CompletableFuture.completedFuture(r);
    }

    private Result<Ack> fail(Throwable t) {
        return Result.err(Database.isUnavailable(t) ? ErrorCode.MAINTENANCE : ErrorCode.INTERNAL, "");
    }

    private static String quote(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') sb.append('\\').append(ch);
            else if (ch < 0x20) sb.append(' ');
            else sb.append(ch);
        }
        return sb.append('"').toString();
    }

    private static ClanRow withState(ClanRow c, ClanState st, long now) {
        long frozenAt = st == ClanState.FROZEN ? (c.frozenAt() > 0 ? c.frozenAt() : now) : 0L;
        int unpaid = st == ClanState.ACTIVE ? 0 : c.unpaidWeeks();
        return new ClanRow(c.id(), c.name(), c.nameKey(), c.tagText(), c.tagKey(), c.tagSpecJson(), c.tagRenderJson(),
                st, unpaid, st == ClanState.ACTIVE ? 0 : c.lastUnpaidWeek(), c.taxPaidWeek(), c.debt(),
                c.level(), c.xp(), c.xpAppliedWeek(), c.bankDep(), c.bankPrize(),
                c.leaderUuid(), c.leaderTier(), c.tierGraceUntil(), c.selectedByRank(),
                c.recruiting(), c.motto(), c.streak(), c.bestStreak(), c.weeklyEffect(), c.weeklyEffectUntil(),
                c.tagChangedAt(), c.leaderChangedAt(), c.leaderXferUntil(), c.dissolveRequestedAt(),
                c.taxHolidayUntil(), c.taxPauseUsedAt(), c.createdAt(), frozenAt, c.disbandedAt(), c.version());
    }
}
