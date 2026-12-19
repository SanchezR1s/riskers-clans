package com.cobblegames.clans.membership;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.CooldownKind;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The real service over the real Jdbc*Dao classes and the real V001 schema on H2 (MariaDB mode). One synchronous connection stands in for the
 * DB thread. Skipped (assumption) when H2 cannot create the schema, like JdbcDaosH2Test. Row-lock CONTENTION between nodes is not covered
 * here (single connection); that is rig test T3. Notifications are off (no Notifier), so no Minecraft Text is ever built.
 */
class DefaultClanServiceH2Test {
    private static final long DAY = 86_400L;
    private static Connection conn;
    private static String schemaProblem;
    private static long now = 1_700_000_000L;

    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_cooldowns", "clan_invites", "clan_requests",
            "clan_events", "clan_notices", "clan_name_reservations", "clan_bans", "clan_audit", "clan_settings", "clan_week_clan"};

    private final Daos daos = JdbcDaos.create();
    private H2Database db;
    private DefaultClanService svc;
    private DefaultMembershipMaintenance maintenance;
    private DefaultDisbandService disband;
    private final List<Long> refreshed = new ArrayList<>();
    private final List<String> auditActions = new ArrayList<>();

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_membership;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            String sql;
            try (InputStream in = DefaultClanServiceH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            for (String stmt : SqlSplitter.split(sql)) {
                try (Statement st = conn.createStatement()) { st.execute(stmt); }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    @AfterAll
    static void close() throws SQLException {
        if (conn != null) conn.close();
    }

    // ------------------------------------------------------------------------------------------------ fakes

    private static final class H2Database implements Database {
        private final DbClock clock = new DbClock();
        @Override public <T> CompletableFuture<T> tx(TxBody<T> body) { return run(body); }
        @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return run(body); }
        @Override public DbExecutor executor() { return null; }
        @Override public DbClock clock() { return clock; }
        @Override public String nodeId() { return "n1"; }

        private synchronized <T> CompletableFuture<T> run(TxBody<T> body) {
            try {
                conn.setAutoCommit(false);
                Tx tx = new Tx() {
                    @Override public Connection conn() { return conn; }
                    @Override public long now() { return now; }
                    @Override public String node() { return "n1"; }
                };
                T r = body.run(tx);
                conn.commit();
                return CompletableFuture.completedFuture(r);
            } catch (Throwable t) {
                try { conn.rollback(); } catch (SQLException ignored) { }
                return CompletableFuture.failedFuture(t);
            }
        }
    }

    private ConfigManager config(String mode) throws Exception {
        Path dir = Files.createTempDirectory("clans-membership-test");
        Files.writeString(dir.resolve("config.json"), "{\"nodeMode\":\"" + mode + "\",\"nodeId\":\"t\"}", StandardCharsets.UTF_8);
        ConfigManager cm = new ConfigManager(dir);
        cm.loadInitial();
        return cm;
    }

    private void wire(ConfigManager cm) {
        db = new H2Database();
        SyncService sync = new SyncService() {
            @Override public CompletableFuture<Void> fullLoad() { return CompletableFuture.completedFuture(null); }
            @Override public void startPolling() { }
            @Override public CompletableFuture<Void> refreshClans(Collection<Long> ids) { refreshed.addAll(ids); return CompletableFuture.completedFuture(null); }
            @Override public boolean inSync() { return true; }
            @Override public NodeState state() { return NodeState.READY; }
        };
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) throws SQLException {
                auditActions.add(action);
                daos.audit().append(tx, new AuditEntry(0L, tx.now(), tx.node(), a, k, c, action, d));
            }
        };
        disband = new DefaultDisbandService(db, daos, sync, audit, cm);
        SnapshotHolder snap = new SnapshotHolder();
        SettingsHolder settings = new SettingsHolder();
        svc = new DefaultClanService(db, daos, sync, audit, disband, snap, settings, cm, Optional::empty, () -> null);
        maintenance = new DefaultMembershipMaintenance(db, daos, sync, audit, disband, svc, settings, cm, () -> null);
    }

    @BeforeEach
    void clean() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        for (String t : TABLES) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        now = 1_700_000_000L;
        refreshed.clear();
        auditActions.clear();
        wire(config("FULL"));
    }

    // ------------------------------------------------------------------------------------------------ fixtures

    private static UUID u(int n) { return new UUID(0L, n); }

    private static Actor actor(int n) { return new Actor(u(n), "P" + n, true, false); }

    private static Actor staff(int n) { return new Actor(u(n), "Staff" + n, true, true); }

    private ClanRow clanRow(long id, String name, int level, UUID leader, Recruiting rec, long bankDep) {
        return new ClanRow(id, name, name.toLowerCase(), "T" + id, "t" + id, "{}", "{}", ClanState.ACTIVE,
                0, 0, 0, 0L,
                level, 0L, 0, bankDep, 0L,
                leader, 0, 0L, "", rec,
                "", 0, 0, "",
                0L, 0L, 0L, 0L, 0L, 0L, 0L,
                now, 0L, 0L, 1L);
    }

    private void seedClan(long id, String name, int level, Recruiting rec, long bankDep, int leaderN) throws Exception {
        db.tx(tx -> {
            daos.clans().insertWithId(tx, clanRow(id, name, level, u(leaderN), rec, bankDep));
            daos.members().insert(tx, new MemberRow(u(leaderN), id, ClanRole.LEADER, now - 100 * DAY, now, "P" + leaderN, true, 0L));
            return null;
        }).get();
    }

    private void seedClan(long id, String name) throws Exception { seedClan(id, name, 1, Recruiting.REQUEST, 0L, (int) id * 1000); }

    private void member(long clanId, int n, ClanRole role, long joinedAt) throws Exception {
        db.tx(tx -> {
            daos.members().insert(tx, new MemberRow(u(n), clanId, role, joinedAt, now, "P" + n, true, 0L));
            return null;
        }).get();
    }

    private void player(int n) throws Exception {
        db.tx(tx -> { daos.players().touch(tx, u(n), "P" + n, true, 0L); return null; }).get();
    }

    private Optional<MemberRow> memberRow(int n) throws Exception {
        return db.read(tx -> daos.members().byUuid(tx, u(n))).get();
    }

    private ClanRow clan(long id) throws Exception {
        return db.read(tx -> daos.clans().byId(tx, id)).get().orElseThrow();
    }

    private static <T> T ok(Result<T> r) {
        assertTrue(r instanceof Result.Ok, () -> "expected Ok but got " + r);
        return ((Result.Ok<T>) r).value();
    }

    private static void err(Result<?> r, ErrorCode code) {
        assertTrue(r instanceof Result.Err, () -> "expected " + code + " but got " + r);
        assertEquals(code, ((Result.Err<?>) r).code(), () -> "wrong code: " + r);
    }

    private static void err(Result<?> r, ErrorCode code, String detailSub) {
        err(r, code);
        assertEquals(detailSub, MembershipRules.detailSub(((Result.Err<?>) r).detail()));
    }

    // ------------------------------------------------------------------------------------------------ invitations and joining

    @Test
    void inviteThenAcceptJoinsAndConsumesInvites() throws Exception {
        seedClan(1, "Alfa");
        ok(svc.invite(actor(1000), u(50), "P50").get());
        // a second invite while the first is alive is refused
        err(svc.invite(actor(1000), u(50), "P50").get(), ErrorCode.CONFLICT, "already_invited");
        ok(svc.acceptInvite(actor(50), "Alfa").get());
        assertEquals(ClanRole.MEMBER, memberRow(50).orElseThrow().role());
        assertTrue(refreshed.contains(1L), "snapshot refreshed before the future completed");
        assertTrue(db.read(tx -> daos.social().invitesFor(tx, u(50))).get().isEmpty());
        assertTrue(clan(1).version() > 1L, "version bumped");
    }

    @Test
    void plainMemberCannotInvite() throws Exception {
        seedClan(1, "Alfa");
        member(1, 7, ClanRole.MEMBER, now);
        err(svc.invite(actor(7), u(50), "P50").get(), ErrorCode.NO_PERMISSION);
    }

    @Test
    void expiredInviteIsNotAcceptedAndCanBeReissued() throws Exception {
        seedClan(1, "Alfa");
        ok(svc.invite(actor(1000), u(50), "P50").get());
        now += MembershipRules.INVITE_TTL_S + 1;
        err(svc.acceptInvite(actor(50), "Alfa").get(), ErrorCode.NOT_FOUND, "invite");
        ok(svc.invite(actor(1000), u(50), "P50").get());
        ok(svc.acceptInvite(actor(50), "Alfa").get());
    }

    @Test
    void oneClanPerPlayerEvenWithInvitesFromTwoClans() throws Exception {
        seedClan(1, "Alfa");
        seedClan(2, "Beta");
        ok(svc.invite(actor(1000), u(50), "P50").get());
        ok(svc.invite(actor(2000), u(50), "P50").get());
        ok(svc.acceptInvite(actor(50), "Alfa").get());
        // joining deleted every invite of the player, so Beta's is gone too
        err(svc.acceptInvite(actor(50), "Beta").get(), ErrorCode.NOT_FOUND, "invite");
        assertEquals(1L, memberRow(50).orElseThrow().clanId());
        // and inviting someone already in a clan is refused
        err(svc.invite(actor(2000), u(50), "P50").get(), ErrorCode.ALREADY_IN_CLAN);
    }

    @Test
    void fullClanRefusesTheEleventhMemberAtLevelOne() throws Exception {
        seedClan(1, "Alfa");
        for (int i = 1; i <= 9; i++) member(1, 100 + i, ClanRole.MEMBER, now);   // leader + 9 = 10 = level-1 slots
        err(svc.invite(actor(1000), u(50), "P50").get(), ErrorCode.CLAN_FULL);
    }

    @Test
    void slotRaceAtTheLimitOnlyOneWins() throws Exception {
        seedClan(1, "Alfa");
        for (int i = 1; i <= 8; i++) member(1, 100 + i, ClanRole.MEMBER, now);   // 9 of 10
        ok(svc.invite(actor(1000), u(50), "P50").get());
        ok(svc.invite(actor(1000), u(51), "P51").get());
        ok(svc.acceptInvite(actor(50), "Alfa").get());
        err(svc.acceptInvite(actor(51), "Alfa").get(), ErrorCode.CLAN_FULL);
        assertTrue(memberRow(51).isEmpty());
    }

    @Test
    void openClanAdmitsAtOnceRequestClanQueuesAndClosedRefuses() throws Exception {
        seedClan(1, "Abierto", 1, Recruiting.OPEN, 0L, 1000);
        seedClan(2, "Solicitud", 1, Recruiting.REQUEST, 0L, 2000);
        seedClan(3, "Cerrado", 1, Recruiting.CLOSED, 0L, 3000);
        player(50);
        ok(svc.requestJoin(actor(50), "Abierto", "").get());
        assertEquals(1L, memberRow(50).orElseThrow().clanId());
        err(svc.requestJoin(actor(60), "Cerrado", "").get(), ErrorCode.STATE_FORBIDS, "closed");
        player(61);
        Result<Ack> queued = svc.requestJoin(actor(61), "Solicitud", "").get();
        // freeText may still be a scaffold stub on this branch; an empty message skips it, so this must be Ok
        ok(queued);
        assertTrue(memberRow(61).isEmpty());
        err(svc.requestJoin(actor(61), "Solicitud", "").get(), ErrorCode.CONFLICT, "already_requested");
        // a plain member cannot answer, the leader can
        member(2, 70, ClanRole.MEMBER, now);
        err(svc.answerRequest(actor(70), u(61), true).get(), ErrorCode.NO_PERMISSION);
        ok(svc.answerRequest(actor(2000), u(61), true).get());
        assertEquals(2L, memberRow(61).orElseThrow().clanId());
        err(svc.answerRequest(actor(2000), u(61), true).get(), ErrorCode.NOT_FOUND, "request");
    }

    @Test
    void declineRemovesOnlyThatInvite() throws Exception {
        seedClan(1, "Alfa");
        seedClan(2, "Beta");
        ok(svc.invite(actor(1000), u(50), "P50").get());
        ok(svc.invite(actor(2000), u(50), "P50").get());
        ok(svc.declineInvite(actor(50), "Alfa").get());
        assertEquals(1, db.read(tx -> daos.social().invitesFor(tx, u(50))).get().size());
        ok(svc.acceptInvite(actor(50), "Beta").get());
    }

    // ------------------------------------------------------------------------------------------------ leaving and kicking

    @Test
    void leaveSetsThreeDayCooldownBlockingAnyClan() throws Exception {
        seedClan(1, "Alfa");
        seedClan(2, "Beta");
        member(1, 7, ClanRole.MEMBER, now);
        ok(svc.leave(actor(7)).get());
        assertTrue(memberRow(7).isEmpty());
        Result<Ack> inv = svc.invite(actor(2000), u(7), "P7").get();
        err(inv, ErrorCode.COOLDOWN, "leave_target");
        err(svc.requestJoin(actor(7), "Beta", "").get(), ErrorCode.COOLDOWN, "leave");
        now += MembershipRules.LEAVE_COOLDOWN_S + 1;
        ok(svc.invite(actor(2000), u(7), "P7").get());
        ok(svc.acceptInvite(actor(7), "Beta").get());
    }

    @Test
    void leaderCannotLeave() throws Exception {
        seedClan(1, "Alfa");
        err(svc.leave(actor(1000)).get(), ErrorCode.STATE_FORBIDS, "leader_leave");
    }

    @Test
    void kickRulesAndSevenDayReinviteBlock() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now);
        member(1, 6, ClanRole.OFFICER, now);
        member(1, 7, ClanRole.MEMBER, now);
        err(svc.kick(actor(5), u(6)).get(), ErrorCode.NO_PERMISSION);          // officer cannot kick officer
        err(svc.kick(actor(5), u(1000)).get(), ErrorCode.STATE_FORBIDS, "leader_target");
        err(svc.kick(actor(7), u(5)).get(), ErrorCode.NO_PERMISSION);          // member cannot kick
        ok(svc.kick(actor(5), u(7)).get());                                    // officer kicks member
        assertTrue(memberRow(7).isEmpty());
        err(svc.invite(actor(1000), u(7), "P7").get(), ErrorCode.COOLDOWN, "reinvite_target");
        err(svc.requestJoin(actor(7), "Alfa", "").get(), ErrorCode.COOLDOWN, "reinvite");
        ok(svc.kick(actor(1000), u(6)).get());                                  // leader kicks officer
        assertEquals(CooldownKind.REINVITE_AFTER_KICK, CooldownKind.valueOf("REINVITE_AFTER_KICK"));
        now += MembershipRules.KICK_REINVITE_S + 1;
        // the LEAVE cooldown was never set by a kick, so after 7 days the player may return
        ok(svc.invite(actor(1000), u(7), "P7").get());
    }

    @Test
    void kickRereadsTheActorRoleInsideTheTransaction() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now);
        member(1, 7, ClanRole.MEMBER, now);
        ok(svc.demote(actor(1000), u(5)).get());
        // officer 5 was demoted a moment ago: a stale cache must not let him act
        err(svc.kick(actor(5), u(7)).get(), ErrorCode.NO_PERMISSION);
    }

    // ------------------------------------------------------------------------------------------------ roles

    @Test
    void maxThreeOfficers() throws Exception {
        seedClan(1, "Alfa", 3, Recruiting.REQUEST, 0L, 1000);
        for (int i = 1; i <= 4; i++) member(1, i, ClanRole.MEMBER, now);
        ok(svc.promote(actor(1000), u(1)).get());
        ok(svc.promote(actor(1000), u(2)).get());
        ok(svc.promote(actor(1000), u(3)).get());
        err(svc.promote(actor(1000), u(4)).get(), ErrorCode.LIMIT_REACHED);
        err(svc.promote(actor(1000), u(1)).get(), ErrorCode.CONFLICT, "already_officer");
        ok(svc.demote(actor(1000), u(1)).get());
        ok(svc.promote(actor(1000), u(4)).get());
        err(svc.promote(actor(1), u(2)).get(), ErrorCode.NO_PERMISSION);        // only the leader changes roles
        err(svc.demote(actor(1000), u(1)).get(), ErrorCode.CONFLICT, "already_member");
        err(svc.promote(actor(1000), u(999)).get(), ErrorCode.NOT_FOUND, "target");
    }

    // ------------------------------------------------------------------------------------------------ leadership

    @Test
    void transferNeedsConfirmationSwapsRolesAndStartsSevenDayCooldown() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now - 20 * DAY);
        member(1, 7, ClanRole.MEMBER, now);
        err(svc.transferLeadership(actor(1000), u(5), false).get(), ErrorCode.NEEDS_CONFIRMATION);
        assertEquals(ClanRole.LEADER, memberRow(1000).orElseThrow().role(), "nothing changed without confirmation");
        err(svc.transferLeadership(actor(5), u(7), true).get(), ErrorCode.NO_PERMISSION);
        err(svc.transferLeadership(actor(1000), u(999), true).get(), ErrorCode.NOT_FOUND, "target");
        ok(svc.transferLeadership(actor(1000), u(5), true).get());
        assertEquals(ClanRole.LEADER, memberRow(5).orElseThrow().role());
        assertEquals(ClanRole.OFFICER, memberRow(1000).orElseThrow().role());
        ClanRow c = clan(1);
        assertEquals(u(5), c.leaderUuid());
        assertEquals(now + 7 * DAY, c.leaderXferUntil());
        err(svc.transferLeadership(actor(5), u(7), true).get(), ErrorCode.COOLDOWN, "xfer");
        now += 7 * DAY + 1;
        ok(svc.transferLeadership(actor(5), u(7), true).get());
        assertEquals(u(7), clan(1).leaderUuid());
    }

    @Test
    void transferWithAllOfficerSeatsTakenDemotesOldLeaderToMember() throws Exception {
        seedClan(1, "Alfa", 3, Recruiting.REQUEST, 0L, 1000);
        member(1, 1, ClanRole.OFFICER, now);
        member(1, 2, ClanRole.OFFICER, now);
        member(1, 3, ClanRole.OFFICER, now);
        member(1, 4, ClanRole.MEMBER, now);
        ok(svc.transferLeadership(actor(1000), u(4), true).get());
        assertEquals(ClanRole.MEMBER, memberRow(1000).orElseThrow().role());   // 3 officers already, no seat
    }

    @Test
    void inactiveLeaderHandsOverToOldestEligibleOfficerAndFormerLeaderCanReclaimForSevenDays() throws Exception {
        long t0 = now;
        seedClan(1, "Alfa");
        db.tx(tx -> { // leader last seen 25 days ago
            daos.members().delete(tx, u(1000));
            daos.members().insert(tx, new MemberRow(u(1000), 1L, ClanRole.LEADER, t0 - 100 * DAY, t0 - 25 * DAY, "P1000", true, 0L));
            return null;
        }).get();
        member(1, 5, ClanRole.OFFICER, t0 - 40 * DAY);
        member(1, 6, ClanRole.OFFICER, t0 - 30 * DAY);
        member(1, 7, ClanRole.MEMBER, t0 - 90 * DAY);
        assertEquals(1, maintenance.runOnce().get());
        assertEquals(u(5), clan(1).leaderUuid(), "oldest eligible OFFICER, not the older plain member");
        assertEquals(ClanRole.LEADER, memberRow(5).orElseThrow().role());
        assertEquals(ClanRole.OFFICER, memberRow(1000).orElseThrow().role());
        assertTrue(auditActions.contains("leader.handover"));
        // the old leader came back and reclaims within 7 days
        now += 3 * DAY;
        ok(svc.claimLeadership(actor(1000)).get());
        assertEquals(u(1000), clan(1).leaderUuid());
        assertEquals(ClanRole.OFFICER, memberRow(5).orElseThrow().role());
    }

    @Test
    void reclaimAfterSevenDaysIsRefused() throws Exception {
        long t0 = now;
        seedClan(1, "Alfa");
        db.tx(tx -> {
            daos.members().delete(tx, u(1000));
            daos.members().insert(tx, new MemberRow(u(1000), 1L, ClanRole.LEADER, t0 - 100 * DAY, t0 - 25 * DAY, "P1000", true, 0L));
            return null;
        }).get();
        member(1, 5, ClanRole.OFFICER, t0 - 40 * DAY);
        assertEquals(1, maintenance.runOnce().get());
        now += 7 * DAY + 10;
        // window over: the former leader is just an officer again and the new leader (seen recently) is active, so there is nothing to claim
        err(svc.claimLeadership(actor(1000)).get(), ErrorCode.STATE_FORBIDS, "leader_active");
        assertEquals(u(5), clan(1).leaderUuid());
    }

    @Test
    void inactiveLeaderWithoutEligibleOfficerChangesNothingAndLogsOncePerDay() throws Exception {
        long t0 = now;
        seedClan(1, "Alfa");
        db.tx(tx -> {
            daos.members().delete(tx, u(1000));
            daos.members().insert(tx, new MemberRow(u(1000), 1L, ClanRole.LEADER, t0 - 100 * DAY, t0 - 25 * DAY, "P1000", true, 0L));
            return null;
        }).get();
        member(1, 5, ClanRole.OFFICER, t0 - 5 * DAY);     // too new
        member(1, 7, ClanRole.MEMBER, t0 - 90 * DAY);     // never eligible
        assertEquals(0, maintenance.runOnce().get());
        assertEquals(u(1000), clan(1).leaderUuid());
        assertEquals(1, auditActions.stream().filter("leader.inactive_no_successor"::equals).count());
        assertEquals(0, maintenance.runOnce().get());
        assertEquals(1, auditActions.stream().filter("leader.inactive_no_successor"::equals).count(), "no spam inside 24 h");
    }

    @Test
    void officerCanClaimFromInactiveLeaderOnlyIfOldestEligible() throws Exception {
        long t0 = now;
        seedClan(1, "Alfa");
        db.tx(tx -> {
            daos.members().delete(tx, u(1000));
            daos.members().insert(tx, new MemberRow(u(1000), 1L, ClanRole.LEADER, t0 - 100 * DAY, t0 - 30 * DAY, "P1000", true, 0L));
            return null;
        }).get();
        member(1, 5, ClanRole.OFFICER, t0 - 40 * DAY);
        member(1, 6, ClanRole.OFFICER, t0 - 30 * DAY);
        err(svc.claimLeadership(actor(6)).get(), ErrorCode.STATE_FORBIDS, "not_oldest");
        ok(svc.claimLeadership(actor(5)).get());
        assertEquals(u(5), clan(1).leaderUuid());
    }

    @Test
    void activeLeaderCannotBeClaimed() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now - 40 * DAY);
        err(svc.claimLeadership(actor(5)).get(), ErrorCode.STATE_FORBIDS, "leader_active");
    }

    // ------------------------------------------------------------------------------------------------ disband

    @Test
    void disbandIsScheduledConfirmedCancelableAndExecutedAfter72Hours() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now - 20 * DAY);
        member(1, 7, ClanRole.MEMBER, now);
        err(svc.requestDisband(actor(5), true).get(), ErrorCode.NO_PERMISSION);
        Result<Ack> ask = svc.requestDisband(actor(1000), false).get();
        err(ask, ErrorCode.NEEDS_CONFIRMATION);
        assertEquals("bank", MembershipRules.detailSub(((Result.Err<?>) ask).detail()));
        assertEquals(0L, clan(1).dissolveRequestedAt());
        ok(svc.requestDisband(actor(1000), true).get());
        long req = clan(1).dissolveRequestedAt();
        assertEquals(now, req);
        err(svc.requestDisband(actor(1000), true).get(), ErrorCode.CONFLICT, "already_pending");
        err(svc.transferLeadership(actor(1000), u(5), true).get(), ErrorCode.STATE_FORBIDS, "disband_pending");
        err(svc.invite(actor(1000), u(50), "P50").get(), ErrorCode.STATE_FORBIDS, "disbanding");
        // not due yet
        now = req + 72 * 3600L - 1;
        assertEquals(0, maintenance.runOnce().get());
        assertEquals(ClanState.ACTIVE, clan(1).state());
        // an officer cancels
        ok(svc.cancelDisband(actor(5)).get());
        assertEquals(0L, clan(1).dissolveRequestedAt());
        err(svc.cancelDisband(actor(5)).get(), ErrorCode.CONFLICT, "not_pending");
        // schedule again and let it run
        ok(svc.requestDisband(actor(1000), true).get());
        long req2 = clan(1).dissolveRequestedAt();
        now = req2 + 72 * 3600L;
        assertEquals(1, maintenance.runOnce().get());
        assertEquals(ClanState.DISBANDED, clan(1).state());
        assertTrue(memberRow(1000).isEmpty() && memberRow(5).isEmpty() && memberRow(7).isEmpty(), "members released");
        assertTrue(refreshed.contains(1L));
        assertTrue(db.read(tx -> daos.social().cooldown(tx, u(1000), CooldownKind.CREATE_AFTER_DISBAND, 0L)).get().isEmpty(),
                "owner 10-24: no cooldown to found a new clan after disbanding");
        List<com.cobblegames.clans.model.Notice> notices = db.read(tx -> daos.social().unreadNotices(tx, u(7))).get();
        assertFalse(notices.isEmpty(), "former members get a login notice");
        assertTrue(notices.stream().anyMatch(n -> n.text().contains("disuelto")), "the final notice says the clan was disbanded");
    }

    @Test
    void richClanNeedsASecondOfficerBeforeTheDisbandRuns() throws Exception {
        seedClan(1, "Rico", 1, Recruiting.REQUEST, 500_000L, 1000);   // above the 100000 default threshold
        member(1, 5, ClanRole.OFFICER, now - 20 * DAY);
        ok(svc.requestDisband(actor(1000), true).get());
        long req = clan(1).dissolveRequestedAt();
        now = req + 72 * 3600L + 5;
        assertEquals(0, maintenance.runOnce().get(), "waits for the second officer");
        assertEquals(ClanState.ACTIVE, clan(1).state());
        err(svc.confirmDisband(actor(1000)).get(), ErrorCode.NO_PERMISSION);        // the leader is not the second officer
        ok(svc.confirmDisband(actor(5)).get());
        err(svc.confirmDisband(actor(5)).get(), ErrorCode.CONFLICT, "already_confirmed");
        assertEquals(1, maintenance.runOnce().get());
        assertEquals(ClanState.DISBANDED, clan(1).state());
    }

    @Test
    void richSoloClanDisbandsWithoutASecondOfficer() throws Exception {
        // 10-31 live case "sky": leader alone, bank 162000 > 100000, nobody could ever confirm -> waited forever
        seedClan(1, "Solo", 1, Recruiting.REQUEST, 162_000L, 1000);
        ok(svc.requestDisband(actor(1000), true).get());
        now = clan(1).dissolveRequestedAt() + 72 * 3600L - 1;
        assertEquals(0, maintenance.runOnce().get(), "still inside the 72 h window");
        now += 1;
        assertEquals(1, maintenance.runOnce().get());
        assertEquals(ClanState.DISBANDED, clan(1).state());
    }

    @Test
    void richClanWithOnlyPlainMembersStillWaitsForAnOfficer() throws Exception {
        // demoting every officer must not skip the check: a second person is in the clan, so it still waits
        seedClan(1, "Rico", 1, Recruiting.REQUEST, 500_000L, 1000);
        member(1, 7, ClanRole.MEMBER, now - 20 * DAY);
        ok(svc.requestDisband(actor(1000), true).get());
        now = clan(1).dissolveRequestedAt() + 72 * 3600L + 5;
        assertEquals(0, maintenance.runOnce().get());
        assertEquals(ClanState.ACTIVE, clan(1).state());
    }

    @Test
    void poorClanDoesNotNeedASecondOfficer() throws Exception {
        seedClan(1, "Pobre");
        member(1, 5, ClanRole.OFFICER, now - 20 * DAY);
        ok(svc.requestDisband(actor(1000), true).get());
        err(svc.confirmDisband(actor(5)).get(), ErrorCode.CONFLICT, "not_needed");
    }

    @Test
    void adminRestoreBringsBackTheClanWithItsLeader() throws Exception {
        seedClan(1, "Alfa");
        member(1, 7, ClanRole.MEMBER, now);
        ok(svc.requestDisband(actor(1000), true).get());
        now = clan(1).dissolveRequestedAt() + 72 * 3600L;
        assertEquals(1, maintenance.runOnce().get());
        err(disband.restore(actor(1), 1L).get(), ErrorCode.NO_PERMISSION);
        ok(disband.restore(staff(1), 1L).get());
        assertEquals(ClanState.ACTIVE, clan(1).state());
        assertEquals(ClanRole.LEADER, memberRow(1000).orElseThrow().role());
        err(disband.restore(staff(1), 1L).get(), ErrorCode.CONFLICT, "not_disbanded");
    }

    @Test
    void adminRestoreBringsBackEveryMemberAndOpensTheCurrentWeek() throws Exception {
        seedClan(1, "Alfa");
        member(1, 7, ClanRole.MEMBER, now - 3 * DAY);
        member(1, 8, ClanRole.OFFICER, now - 2 * DAY);
        ok(svc.requestDisband(actor(1000), true).get());
        now = clan(1).dissolveRequestedAt() + 72 * 3600L;
        assertEquals(1, maintenance.runOnce().get());
        assertTrue(memberRow(7).isEmpty() && memberRow(8).isEmpty(), "disband released the members");
        ok(disband.restore(staff(1), 1L).get());
        assertEquals(ClanRole.LEADER, memberRow(1000).orElseThrow().role());
        assertEquals(ClanRole.MEMBER, memberRow(7).orElseThrow().role(), "second member is back");
        assertEquals(1L, memberRow(7).orElseThrow().clanId());
        assertEquals(ClanRole.OFFICER, memberRow(8).orElseThrow().role(), "roles survive the restore");
        int week = new com.cobblegames.clans.week.WeekCalendar(java.time.ZoneId.of("America/Santiago")).weekIdOf(now);
        var cw = db.read(tx -> daos.weeks().clanWeek(tx, week, 1L)).get().orElseThrow(() -> new AssertionError("no clan_week_clan row for the open week"));
        assertEquals(3, cw.memberSnapshotN());
    }

    @Test
    void restoreSkipsAMemberWhoJoinedAnotherClanInTheMeantime() throws Exception {
        seedClan(1, "Alfa");
        seedClan(2, "Beta");
        member(1, 7, ClanRole.MEMBER, now - 3 * DAY);
        ok(svc.requestDisband(actor(1000), true).get());
        now = clan(1).dissolveRequestedAt() + 72 * 3600L;
        assertEquals(1, maintenance.runOnce().get());
        member(2, 7, ClanRole.MEMBER, now);
        ok(disband.restore(staff(1), 1L).get());
        assertEquals(2L, memberRow(7).orElseThrow().clanId(), "stays where he is");
        assertEquals(ClanState.ACTIVE, clan(1).state());
    }

    private void disbandAndReleaseKeys(long id, int leaderN) throws Exception {
        ok(svc.requestDisband(actor(leaderN), true).get());
        now = clan(id).dissolveRequestedAt() + 72 * 3600L;
        assertEquals(1, maintenance.runOnce().get());
        now += 31 * DAY;
        maintenance.runOnce().get();
        assertTrue(clan(id).nameKey().startsWith("~") && clan(id).tagKey().startsWith("~"), "keys freed after 30 days");
    }

    private void forceKeys(long id, String nameKey, String tagKey) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("UPDATE clans SET name_key='" + nameKey + "', tag_key='" + tagKey + "' WHERE id=" + id);
        }
    }

    @Test
    void restoreAfterReservationClaimsTheFreedKeysWhenStillFree() throws Exception {
        seedClan(1, "Alfa");
        disbandAndReleaseKeys(1, 1000);
        ok(disband.restore(staff(1), 1L).get());
        ClanRow c = clan(1);
        assertEquals(ClanState.ACTIVE, c.state());
        assertEquals(com.cobblegames.clans.tag.TagSanitizer.skeleton("Alfa"), c.nameKey(), "name key re-derived from the display name");
        assertEquals(com.cobblegames.clans.tag.TagSanitizer.skeleton("T1"), c.tagKey(), "tag key re-derived from the tag text");
        assertEquals(ClanRole.LEADER, memberRow(1000).orElseThrow().role());
        assertTrue(db.read(tx -> daos.reservations().byClanId(tx, 1L)).get().isEmpty(), "claim reservation released");
    }

    @Test
    void restoreAfterReservationIsRefusedWhenNameOrTagWasTakenAndWritesNothing() throws Exception {
        seedClan(1, "Alfa");
        seedClan(2, "Beta");
        disbandAndReleaseKeys(1, 1000);
        // someone founded a clan with the same name key in the meantime
        forceKeys(2, com.cobblegames.clans.tag.TagSanitizer.skeleton("Alfa"), "OTHER");
        err(disband.restore(staff(1), 1L).get(), ErrorCode.CONFLICT, "name_released");
        assertEquals(ClanState.DISBANDED, clan(1).state());
        assertTrue(clan(1).nameKey().startsWith("~"));
        assertTrue(memberRow(1000).isEmpty(), "no leader re-inserted by a refused restore");
        assertTrue(db.read(tx -> daos.reservations().byClanId(tx, 1L)).get().isEmpty(), "no half-claimed reservation");
        // same for the tag key
        forceKeys(2, "beta", com.cobblegames.clans.tag.TagSanitizer.skeleton("T1"));
        err(disband.restore(staff(1), 1L).get(), ErrorCode.CONFLICT, "name_released");
        assertEquals(ClanState.DISBANDED, clan(1).state());
        // once the other clan lets go, the restore works
        forceKeys(2, "beta", "t2");
        ok(disband.restore(staff(1), 1L).get());
        assertEquals(ClanState.ACTIVE, clan(1).state());
    }

    // ------------------------------------------------------------------------------------------------ motto / recruiting / admin

    @Test
    void recruitingChangeIsOfficerLevelAndBumpsVersion() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.OFFICER, now);
        member(1, 7, ClanRole.MEMBER, now);
        long v0 = clan(1).version();
        err(svc.setRecruiting(actor(7), Recruiting.OPEN).get(), ErrorCode.NO_PERMISSION);
        ok(svc.setRecruiting(actor(5), Recruiting.OPEN).get());
        assertEquals(Recruiting.OPEN, clan(1).recruiting());
        assertTrue(clan(1).version() > v0);
        assertTrue(db.read(tx -> daos.events().since(tx, 0L, 0L)).get().stream().anyMatch(e -> e.clanId() == 1L && e.version() > v0),
                "a clan_events row was appended for the new version");
    }

    @Test
    void clearingTheMottoNeedsNoSanitizer() throws Exception {
        seedClan(1, "Alfa");
        ok(svc.setMotto(actor(1000), "   ").get());
        assertEquals("", clan(1).motto());
    }

    @Test
    void adminForceMoveRespectsOfficerCapAndSinglePk() throws Exception {
        seedClan(1, "Alfa", 3, Recruiting.CLOSED, 0L, 1000);
        seedClan(2, "Beta");
        for (int i = 1; i <= 3; i++) member(1, i, ClanRole.OFFICER, now);
        player(50);
        err(svc.adminForceMove(actor(1), u(50), 1L, ClanRole.MEMBER).get(), ErrorCode.NO_PERMISSION, "staff");
        ok(svc.adminForceMove(staff(1), u(50), 1L, ClanRole.MEMBER).get());          // bypasses the CLOSED recruiting
        assertEquals(1L, memberRow(50).orElseThrow().clanId());
        err(svc.adminForceMove(staff(1), u(50), 1L, ClanRole.OFFICER).get(), ErrorCode.LIMIT_REACHED);
        ok(svc.adminForceMove(staff(1), u(50), 2L, ClanRole.MEMBER).get());          // moves across clans
        assertEquals(2L, memberRow(50).orElseThrow().clanId());
        err(svc.adminForceMove(staff(1), u(1000), 2L, ClanRole.MEMBER).get(), ErrorCode.STATE_FORBIDS, "leader_moves");
        ok(svc.adminForceMove(staff(1), u(50), 0L, ClanRole.MEMBER).get());          // removal
        assertTrue(memberRow(50).isEmpty());
        err(svc.adminForceMove(staff(1), u(50), 0L, ClanRole.MEMBER).get(), ErrorCode.NOT_IN_CLAN);
        assertTrue(refreshed.containsAll(List.of(1L, 2L)));
    }

    @Test
    void adminCanMakeSomeoneLeaderAndOldLeaderStepsDown() throws Exception {
        seedClan(1, "Alfa");
        member(1, 5, ClanRole.MEMBER, now);
        ok(svc.adminForceMove(staff(1), u(5), 1L, ClanRole.LEADER).get());
        assertEquals(u(5), clan(1).leaderUuid());
        assertEquals(ClanRole.LEADER, memberRow(5).orElseThrow().role());
        assertEquals(ClanRole.OFFICER, memberRow(1000).orElseThrow().role());
    }

    // ------------------------------------------------------------------------------------------------ node gating

    @Test
    void displayNodesRefuseEveryWrite() throws Exception {
        seedClan(1, "Alfa");
        wire(config("DISPLAY"));
        err(svc.invite(actor(1000), u(50), "P50").get(), ErrorCode.NODE_READ_ONLY);
        err(svc.leave(actor(1000)).get(), ErrorCode.NODE_READ_ONLY);
        err(svc.requestJoin(actor(50), "Alfa", "").get(), ErrorCode.NODE_READ_ONLY);
        err(svc.adminForceMove(staff(1), u(50), 1L, ClanRole.MEMBER).get(), ErrorCode.NODE_READ_ONLY);
        assertFalse(memberRow(50).isPresent());
    }

    @Test
    void databaseOutageSurfacesAsMaintenanceNeverAnException() throws Exception {
        seedClan(1, "Alfa");
        Database down = new Database() {
            @Override public <T> CompletableFuture<T> tx(TxBody<T> b) { return CompletableFuture.failedFuture(new java.sql.SQLTransientConnectionException("down")); }
            @Override public <T> CompletableFuture<T> read(TxBody<T> b) { return CompletableFuture.failedFuture(new java.sql.SQLTransientConnectionException("down")); }
            @Override public DbExecutor executor() { return null; }
            @Override public DbClock clock() { return new DbClock(); }
            @Override public String nodeId() { return "n1"; }
        };
        ConfigManager cm = config("FULL");
        DefaultClanService broken = new DefaultClanService(down, daos, new SyncService() {
            @Override public CompletableFuture<Void> fullLoad() { return CompletableFuture.completedFuture(null); }
            @Override public void startPolling() { }
            @Override public CompletableFuture<Void> refreshClans(Collection<Long> ids) { return CompletableFuture.completedFuture(null); }
            @Override public boolean inSync() { return true; }
            @Override public NodeState state() { return NodeState.READY; }
        }, new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) { }
        }, disband, new SnapshotHolder(), new SettingsHolder(), cm, Optional::empty, () -> null);
        SnapshotHolder snap = new SnapshotHolder();
        snap.publish(new com.cobblegames.clans.sync.ClanSnapshot(
                java.util.Map.of(u(7), new com.cobblegames.clans.model.PlayerClanView(u(7), 1L, ClanRole.MEMBER, com.cobblegames.clans.model.TagRender.EMPTY, 1L)),
                java.util.Map.of(), java.util.Map.of(), List.of(), 0L, 0L, false));
        DefaultClanService brokenWithSnapshot = new DefaultClanService(down, daos, new SyncService() {
            @Override public CompletableFuture<Void> fullLoad() { return CompletableFuture.completedFuture(null); }
            @Override public void startPolling() { }
            @Override public CompletableFuture<Void> refreshClans(Collection<Long> ids) { return CompletableFuture.completedFuture(null); }
            @Override public boolean inSync() { return true; }
            @Override public NodeState state() { return NodeState.READY; }
        }, new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) { }
        }, disband, snap, new SettingsHolder(), cm, Optional::empty, () -> null);
        err(brokenWithSnapshot.leave(actor(7)).get(), ErrorCode.MAINTENANCE);
        err(brokenWithSnapshot.kick(actor(7), u(8)).get(), ErrorCode.MAINTENANCE);
        // with no snapshot entry the failed membership read is treated as 'not in a clan', still no exception
        err(broken.leave(actor(7)).get(), ErrorCode.NOT_IN_CLAN);
    }
}
