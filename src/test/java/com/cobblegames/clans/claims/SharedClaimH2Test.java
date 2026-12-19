package com.cobblegames.clans.claims;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.store.jdbc.JdbcSharedClaimDao;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** JdbcSharedClaimDao + DefaultSharedClaimService on the real V001 + V003 schema (H2, MariaDB mode). One connection stands in for the DB thread. */
class SharedClaimH2Test {
    private static Connection conn;
    private static String schemaProblem;
    private static final long NOW = 1_700_000_000L;

    private final Daos daos = JdbcDaos.create();
    private final JdbcSharedClaimDao dao = new JdbcSharedClaimDao();
    private final List<String> audits = new ArrayList<>();
    private SharedClaimService svc;
    private SharedClaimIndex published = SharedClaimIndex.EMPTY;

    private static UUID u(int n) { return new UUID(0L, n); }
    private static Actor actor(int n) { return new Actor(u(n), "P" + n, true, false); }
    private static UUID claim(int n) { return new UUID(5L, n); }

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_shared;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            for (String f : new String[] {"V001__initial", "V003__shared_claims"}) {
                String sql;
                try (InputStream in = SharedClaimH2Test.class.getResourceAsStream("/db/migrations/" + f + ".sql")) {
                    sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                for (String stmt : SqlSplitter.split(sql)) {
                    try (Statement st = conn.createStatement()) { st.execute(stmt); }
                }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    @AfterAll
    static void close() throws SQLException { if (conn != null) conn.close(); }

    private static Tx tx0() {
        return new Tx() {
            @Override public Connection conn() { return conn; }
            @Override public long now() { return NOW; }
            @Override public String node() { return "survival"; }
        };
    }

    private static final class H2Database implements Database {
        private final DbClock clock = new DbClock();
        @Override public <T> CompletableFuture<T> tx(TxBody<T> body) { return run(body); }
        @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return run(body); }
        @Override public DbExecutor executor() { return null; }
        @Override public DbClock clock() { return clock; }
        @Override public String nodeId() { return "survival"; }

        private synchronized <T> CompletableFuture<T> run(TxBody<T> body) {
            try {
                conn.setAutoCommit(false);
                T r = body.run(tx0());
                conn.commit();
                return CompletableFuture.completedFuture(r);
            } catch (Throwable t) {
                try { conn.rollback(); } catch (SQLException ignored) { }
                return CompletableFuture.failedFuture(t);
            }
        }
    }

    @BeforeEach
    void clean() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the schema: " + schemaProblem);
        for (String t : new String[] {"clan_shared_claims", "clan_members", "clans", "clan_audit"}) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        conn.setAutoCommit(true);
        audits.clear();
        published = SharedClaimIndex.EMPTY;
        H2Database db = new H2Database();
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) throws SQLException {
                audits.add(action);
                daos.audit().append(tx, new AuditEntry(0L, tx.now(), tx.node(), a, k, c, action, d));
            }
        };
        svc = new DefaultSharedClaimService(db, daos, dao, audit, ix -> published = ix);
        db.tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(10, "Alfa", 1, ClanState.ACTIVE, 1, u(1)));
            daos.members().insert(tx, TestRows.member(u(1), 10, ClanRole.LEADER, 1, "P1"));
            daos.members().insert(tx, TestRows.member(u(2), 10, ClanRole.MEMBER, 1, "P2"));
            return null;
        }).get();
    }

    private void sql(String s) throws SQLException {
        try (Statement st = conn.createStatement()) { st.execute(s); }
    }

    @Test
    void shareWritesRowAuditsAndPublishesIndex() throws Exception {
        Result<SharedClaimService.ShareResult> r = svc.share(actor(2), claim(1), "minecraft:overworld", "casa").get();
        assertTrue(((Result.Ok<SharedClaimService.ShareResult>) r).value().changed());
        assertEquals(10L, published.get(claim(1)).clanId());
        assertEquals(u(2), published.get(claim(1)).ownerUuid());
        assertEquals(List.of("claim.share"), audits);
        Result.Ok<SharedClaimService.ShareResult> again = (Result.Ok<SharedClaimService.ShareResult>) svc.share(actor(2), claim(1), "minecraft:overworld", "casa").get();
        assertFalse(again.value().changed());
        assertEquals(List.of("claim.share"), audits);
    }

    @Test
    void playerWithoutClanCannotShare() throws Exception {
        Result<SharedClaimService.ShareResult> r = svc.share(actor(9), claim(1), "d", "x").get();
        assertEquals(ErrorCode.NOT_IN_CLAN, ((Result.Err<?>) r).code());
        assertTrue(published.isEmpty());
    }

    @Test
    void unshareByOwnerOrStaffOnly() throws Exception {
        svc.share(actor(2), claim(1), "d", "casa").get();
        assertEquals(ErrorCode.NO_PERMISSION, ((Result.Err<?>) svc.unshare(actor(1), claim(1)).get()).code());
        assertEquals(ErrorCode.NOT_FOUND, ((Result.Err<?>) svc.unshare(actor(2), claim(2)).get()).code());
        assertTrue(svc.unshare(new Actor(u(1), "Staff", true, true), claim(1)).get().isOk());
        assertTrue(published.isEmpty());
        assertEquals(List.of("claim.share", "claim.unshare"), audits);
    }

    @Test
    void ownerLeavingTheClanDropsTheirSharesButNotOthers() throws Exception {
        svc.share(actor(2), claim(1), "d", "a").get();
        svc.share(actor(1), claim(2), "d", "b").get();
        sql("DELETE FROM clan_members WHERE uuid='" + u(2) + "'");
        svc.reload().get();
        assertNull(published.get(claim(1)));
        assertEquals(u(1), published.get(claim(2)).ownerUuid());
        assertTrue(audits.contains("claim.share_dropped"));
    }

    @Test
    void reshareWithNewClanReplacesRowAndLimitIsEnforced() throws Exception {
        svc.share(actor(2), claim(1), "d", "a").get();
        sql("DELETE FROM clan_members WHERE uuid='" + u(2) + "'");
        new H2Database().tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(20, "Beta", 1, ClanState.ACTIVE, 1, u(3)));
            daos.members().insert(tx, TestRows.member(u(2), 20, ClanRole.MEMBER, 1, "P2"));
            return null;
        }).get();
        assertTrue(svc.share(actor(2), claim(1), "d", "a").get().isOk());
        assertEquals(20L, published.get(claim(1)).clanId());
        assertEquals(1, dao.countByOwner(tx0(), "survival", u(2)));
        for (int i = 2; i <= SharedClaimService.MAX_PER_OWNER; i++) svc.share(actor(2), claim(i), "d", "c" + i).get();
        assertEquals(ErrorCode.LIMIT_REACHED, ((Result.Err<?>) svc.share(actor(2), claim(1000), "d", "x").get()).code());
    }

    @Test
    void otherServersRowsAreNotInThisIndex() throws Exception {
        dao.upsert(tx0(), new SharedClaim("survival2", claim(7), u(1), 10L, "d", "x", NOW));
        svc.reload().get();
        assertTrue(published.isEmpty());
        assertEquals(1, dao.byServer(tx0(), "survival2").size());
    }
}
