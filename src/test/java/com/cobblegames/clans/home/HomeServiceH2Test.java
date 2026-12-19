package com.cobblegames.clans.home;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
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
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.store.jdbc.JdbcHomeDao;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** DefaultHomeService + JdbcHomeDao on the real V001 schema (clan_meta, no migration needed). */
class HomeServiceH2Test {
    private static Connection conn;
    private static String schemaProblem;
    private static final long NOW = 1_700_000_000L;

    private final Daos daos = JdbcDaos.create();
    private final List<String> audits = new ArrayList<>();
    private HomeService svc;

    private static UUID u(int n) { return new UUID(0L, n); }
    private static Actor actor(int n) { return new Actor(u(n), "P" + n, true, false); }
    private static final ClanHome HOME = new ClanHome("survival", "minecraft:overworld", 10, 64, -20, 90, 0, new UUID(5, 1), u(1));

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_home;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (InputStream in = HomeServiceH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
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
        for (String t : new String[] {"clan_members", "clans", "clan_audit"}) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        try (Statement st = conn.createStatement()) { st.execute("DELETE FROM clan_meta WHERE meta_key LIKE 'home:%'"); }
        conn.setAutoCommit(true);
        audits.clear();
        H2Database db = new H2Database();
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) throws SQLException {
                audits.add(action);
                daos.audit().append(tx, new AuditEntry(0L, tx.now(), tx.node(), a, k, c, action, d));
            }
        };
        svc = new DefaultHomeService(db, daos, new JdbcHomeDao(), audit);
        db.tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(10, "Alfa", 1, ClanState.ACTIVE, 1, u(1)));
            daos.clans().insertWithId(tx, TestRows.clan(11, "Beta", 1, ClanState.ACTIVE, 1, u(5)));
            daos.members().insert(tx, TestRows.member(u(1), 10, ClanRole.LEADER, 1, "P1"));
            daos.members().insert(tx, TestRows.member(u(2), 10, ClanRole.OFFICER, 1, "P2"));
            daos.members().insert(tx, TestRows.member(u(3), 10, ClanRole.MEMBER, 1, "P3"));
            daos.members().insert(tx, TestRows.member(u(5), 11, ClanRole.LEADER, 1, "P5"));
            return null;
        }).get();
    }

    @Test
    void leaderSetsAndEveryoneOfTheClanReadsIt() throws Exception {
        assertTrue(svc.set(actor(1), HOME, ClanSettings.defaults()).get().isOk());
        assertEquals(HOME, svc.find(10).get().orElseThrow());
        assertTrue(svc.find(11).get().isEmpty(), "other clans see nothing");
        assertEquals(List.of("home.set"), audits);
    }

    @Test
    void replacingKeepsOneRow() throws Exception {
        svc.set(actor(1), HOME, ClanSettings.defaults()).get();
        ClanHome moved = new ClanHome("survival", "minecraft:overworld", 99, 70, 99, 0, 0, HOME.claimId(), HOME.owner());
        svc.set(actor(1), moved, ClanSettings.defaults()).get();
        assertEquals(moved, svc.find(10).get().orElseThrow());
        assertEquals(List.of("home.set", "home.set"), audits);
    }

    @Test
    void officerAndMemberAreRefusedByDefaultButOfficerPassesWhenAllowed() throws Exception {
        assertEquals(ErrorCode.NO_PERMISSION, ((Result.Err<?>) svc.set(actor(2), HOME, ClanSettings.defaults()).get()).code());
        assertEquals(ErrorCode.NO_PERMISSION, ((Result.Err<?>) svc.set(actor(3), HOME, new ClanSettings(Map.of("homeSetRole", "2"))).get()).code());
        assertTrue(svc.set(actor(2), HOME, new ClanSettings(Map.of("homeSetRole", "2"))).get().isOk());
        assertTrue(audits.contains("home.set"));
    }

    @Test
    void outsiderIsNotInAClan() throws Exception {
        assertEquals(ErrorCode.NOT_IN_CLAN, ((Result.Err<?>) svc.set(actor(9), HOME, ClanSettings.defaults()).get()).code());
        assertEquals(ErrorCode.NOT_IN_CLAN, ((Result.Err<?>) svc.clear(actor(9), ClanSettings.defaults()).get()).code());
    }

    @Test
    void clearDeletesAndSecondClearIsNotFound() throws Exception {
        svc.set(actor(1), HOME, ClanSettings.defaults()).get();
        assertEquals(ErrorCode.NO_PERMISSION, ((Result.Err<?>) svc.clear(actor(3), ClanSettings.defaults()).get()).code());
        assertTrue(svc.clear(actor(1), ClanSettings.defaults()).get().isOk());
        assertTrue(svc.find(10).get().isEmpty());
        assertEquals(ErrorCode.NOT_FOUND, ((Result.Err<?>) svc.clear(actor(1), ClanSettings.defaults()).get()).code());
        assertEquals(List.of("home.set", "home.clear"), audits);
    }

    @Test
    void aCorruptRowReadsAsNoBase() throws Exception {
        try (Statement st = conn.createStatement()) { st.execute("INSERT INTO clan_meta(meta_key, meta_value) VALUES('home:10', 'garbage')"); }
        assertTrue(svc.find(10).get().isEmpty());
    }

    @Test
    void anOverlongBaseIsRefusedNotTruncated() throws Exception {
        ClanHome huge = new ClanHome("survival", "x".repeat(200), 0, 0, 0, 0, 0, HOME.claimId(), HOME.owner());
        assertEquals(ErrorCode.CONFLICT, ((Result.Err<?>) svc.set(actor(1), huge, ClanSettings.defaults()).get()).code());
        assertTrue(svc.find(10).get().isEmpty());
    }
}
