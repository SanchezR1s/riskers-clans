package com.cobblegames.clans.sync;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.JdbcDatabase;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.node.NodeMode;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Drives the REAL DefaultSyncService (full load, event poll, read-your-write, kill-switch, DB failure and recovery) against H2 in MariaDB mode
 * through the real JdbcDatabase and DbExecutor. Skipped, never faked, when H2 cannot build the schema or answer the clock query.
 */
class DefaultSyncServiceH2Test {
    private static final AtomicBoolean DOWN = new AtomicBoolean();
    private static DataSource ds;
    private static DbExecutor exec;
    private static JdbcDatabase db;
    private static String problem;

    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_events", "clan_meta", "clan_weeks", "clan_week_mission",
            "clan_week_member", "clan_settings", "clan_week_clan"};

    private final Daos daos = JdbcDaos.create();
    private final SnapshotHolder snapshot = new SnapshotHolder();
    private final SettingsHolder settings = new SettingsHolder();
    private DefaultSyncService sync;
    private ClansConfig cfg;

    /** A DataSource that can be switched off to simulate the database going away. */
    private static final class Switchable implements DataSource {
        private final DataSource inner;
        Switchable(DataSource inner) { this.inner = inner; }
        @Override public Connection getConnection() throws SQLException {
            if (DOWN.get()) throw new SQLTransientConnectionException("simulated outage", "08001");
            return wrap(inner.getConnection());
        }
        @Override public Connection getConnection(String u, String p) throws SQLException { return getConnection(); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("no"); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }

    /**
     * H2 types UNIX_TIMESTAMP and SIGNED as INTEGER, so DbClock's "* 1000" overflows in 2026. MariaDB returns a DECIMAL and is fine; the proxy only widens that
     * one literal so the production query text is exercised unchanged.
     */
    private static Connection wrap(Connection real) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(DefaultSyncServiceH2Test.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, m, args) -> {
                    try {
                        Object r = m.invoke(real, args);
                        return m.getName().equals("createStatement") && r instanceof Statement st ? wrapStatement(st) : r;
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static Statement wrapStatement(Statement real) {
        return (Statement) java.lang.reflect.Proxy.newProxyInstance(DefaultSyncServiceH2Test.class.getClassLoader(), new Class<?>[]{Statement.class},
                (proxy, m, args) -> {
                    try {
                        Object[] a = args;
                        if (m.getName().equals("executeQuery") && a != null && a.length == 1 && a[0] instanceof String sql
                                && sql.contains("UNIX_TIMESTAMP(NOW(3)) * 1000")) {
                            a = new Object[]{sql.replace("* 1000", "* CAST(1000 AS BIGINT)").replace("AS SIGNED", "AS BIGINT")};
                        }
                        return m.invoke(real, a);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @BeforeAll
    static void boot() {
        try {
            JdbcDataSource h2 = new JdbcDataSource();
            h2.setURL("jdbc:h2:mem:clans_sync;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            ds = new Switchable(h2);
            String sql;
            try (InputStream in = DefaultSyncServiceH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            try (Connection c = ds.getConnection()) {
                for (String stmt : SqlSplitter.split(sql)) {
                    try (Statement st = c.createStatement()) { st.execute(stmt); }
                }
                new DbClock().measure(c);
            }
            exec = new DbExecutor();
            db = new JdbcDatabase(ds, exec, new DbClock(), "t1");
        } catch (Exception e) {
            problem = e.toString();
            System.err.println("[DefaultSyncServiceH2Test] skipped: " + e);
        }
    }

    @AfterAll
    static void shutdown() {
        if (exec != null) exec.close();
    }

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(problem == null, "H2 cannot host the sync test: " + problem);
        DOWN.set(false);
        try (Connection c = ds.getConnection()) {
            for (String t : TABLES) {
                try (Statement st = c.createStatement()) { st.execute("DELETE FROM " + t); }
            }
        }
        cfg = new ClansConfig();
        cfg.nodeId = "t1";
        cfg.nodeMode = NodeMode.FULL;
        snapshot.publish(ClanSnapshot.EMPTY);
        settings.publish(com.cobblegames.clans.config.ClanSettings.defaults());
        sync = new DefaultSyncService(db, daos, snapshot, settings, () -> cfg, new DefaultViewAssembler(db.clock()::nowSeconds),
                new JsonSnapshotFile(java.nio.file.Path.of("target-not-used", "x.json")), new NoopRedisNotifier(), false);
    }

    private static <T> T await(Future<T> f) throws Exception {
        try { return f.get(15, TimeUnit.SECONDS); } catch (ExecutionException e) { throw e.getCause() instanceof Exception ex ? ex : e; }
    }

    private void createClan(long id, String name, int level, UUID leader, String leaderName) throws Exception {
        await(db.tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(id, name, level, ClanState.ACTIVE, 1, leader));
            daos.members().insert(tx, TestRows.member(leader, id, ClanRole.LEADER, 1, leaderName));
            return null;
        }));
    }

    @Test
    void fullLoadThenEventPollTracksCreateUpdateAndDisband() throws Exception {
        UUID a = TestRows.uuid(1), b = TestRows.uuid(2);
        createClan(10, "Alfa", 1, a, "Ana");
        assertEquals(NodeState.BOOTING, sync.state());
        await(sync.fullLoad());
        assertEquals(NodeState.READY, sync.state());
        assertTrue(sync.inSync());
        assertEquals("Alfa", snapshot.get().clan(10).orElseThrow().name());
        assertEquals("Ana", snapshot.get().clan(10).orElseThrow().leaderName());
        assertEquals(10L, snapshot.get().playerOf(a).orElseThrow().clanId());
        assertFalse(snapshot.get().stale());

        // another node creates a clan and joins a member to the first: the poll picks both up from clan_events
        createClan(11, "Beta", 5, b, "Bob");
        await(sync.pollOnce());
        assertEquals(List.of(11L, 10L), snapshot.get().ranking());          // GOLD before BRONZE
        await(db.tx(tx -> {
            daos.members().insert(tx, TestRows.member(TestRows.uuid(3), 10, ClanRole.MEMBER, 2, "Cleo"));
            daos.clans().touch(tx, 10, EventKind.MEMBERS);
            return null;
        }));
        await(sync.pollOnce());
        assertEquals(2, snapshot.get().clan(10).orElseThrow().memberCount());
        assertEquals(10L, snapshot.get().playerOf(TestRows.uuid(3)).orElseThrow().clanId());

        // an optimistic update from elsewhere changes the level
        await(db.tx(tx -> {
            ClanRow cur = daos.clans().byId(tx, 10).orElseThrow();
            daos.clans().updateIfVersion(tx, TestRows.clan(10, "Alfa", 3, ClanState.ACTIVE, cur.version(), a), cur.version());
            return null;
        }));
        await(sync.pollOnce());
        assertEquals(3, snapshot.get().clan(10).orElseThrow().level());

        // disband: the clan and all of its players leave the snapshot
        await(db.tx(tx -> {
            ClanRow cur = daos.clans().byId(tx, 10).orElseThrow();
            daos.clans().updateIfVersion(tx, TestRows.clan(10, "Alfa", 3, ClanState.DISBANDED, cur.version(), a), cur.version());
            daos.members().delete(tx, a);
            daos.members().delete(tx, TestRows.uuid(3));
            return null;
        }));
        await(sync.pollOnce());
        assertTrue(snapshot.get().clan(10).isEmpty());
        assertTrue(snapshot.get().playerOf(a).isEmpty());
        assertTrue(snapshot.get().playerOf(b).isPresent());
    }

    @Test
    void refreshClansIsReadYourWriteWithoutWaitingForThePoll() throws Exception {
        UUID a = TestRows.uuid(1);
        await(sync.fullLoad());
        createClan(20, "Gama", 2, a, "Ana");
        assertTrue(snapshot.get().clan(20).isEmpty());
        await(sync.refreshClans(List.of(20L)));
        assertEquals("Gama", snapshot.get().clan(20).orElseThrow().name());
        assertEquals(20L, snapshot.get().clanIdByNameKey().get("gama"));
        // a refresh of an id that never existed is a no-op, not an error
        await(sync.refreshClans(List.of(9999L)));
        await(sync.refreshClans(List.of()));
    }

    @Test
    void killSwitchSettingReachesTheHolderWithinOnePoll() throws Exception {
        await(sync.fullLoad());
        assertFalse(settings.get().frozenAll());
        await(db.tx(tx -> { daos.settings().set(tx, "frozen_all", "true"); return null; }));
        await(sync.pollOnce());
        assertTrue(settings.get().frozenAll());
        assertEquals(NodeState.READ_ONLY, sync.state());
        await(db.tx(tx -> { daos.settings().set(tx, "frozen_all", "false"); return null; }));
        await(sync.pollOnce());
        assertEquals(NodeState.READY, sync.state());
    }

    @Test
    void missionsFollowTheOpenWeekAndProgressEvents() throws Exception {
        UUID a = TestRows.uuid(1);
        createClan(30, "Delta", 1, a, "Ana");
        await(sync.fullLoad());
        int week = WeekIds.current(db.clock().nowSeconds(), ZoneId.of(cfg.timezone));
        // no week row yet: the previous week is shown, with no missions
        assertTrue(snapshot.get().clan(30).orElseThrow().missions().isEmpty());

        await(db.tx(tx -> {
            daos.weeks().upsertWeek(tx, new WeekRow(week, "[]", "OPEN", 1, 0, 0));
            daos.weeks().insertMissions(tx, List.of(new MissionRow(30, week, 0, MissionType.GRAN_META, 1000, 0, 1),
                    new MissionRow(30, week, 1, MissionType.CAPTURADORES, 100, 0, 2)));
            daos.events().append(tx, 30, EventKind.MISSIONS, 1);
            return null;
        }));
        await(sync.pollOnce());
        assertEquals(2, snapshot.get().clan(30).orElseThrow().missions().size());

        await(db.tx(tx -> {
            daos.weeks().addProgress(tx, 30, week, a, MissionType.CAPTURADORES, 40, 0);
            daos.events().append(tx, 30, EventKind.PROGRESS, 1);
            return null;
        }));
        await(sync.pollOnce());
        assertEquals(40L, snapshot.get().clan(30).orElseThrow().missions().get(0).progress());
        assertEquals(40L, snapshot.get().clan(30).orElseThrow().missions().get(1).progress());
    }

    @Test
    void databaseOutageKeepsServingTheCacheAsStaleThenReloadsEverythingOnRecovery() throws Exception {
        UUID a = TestRows.uuid(1);
        createClan(40, "Epsilon", 1, a, "Ana");
        await(sync.fullLoad());
        assertFalse(snapshot.get().stale());

        DOWN.set(true);
        assertThrows(Exception.class, () -> await(sync.pollOnce()));
        assertTrue(snapshot.get().stale());
        assertEquals("Epsilon", snapshot.get().clan(40).orElseThrow().name());       // still served
        assertEquals(NodeState.DB_DOWN, sync.state());
        assertFalse(sync.inSync());
        assertThrows(Exception.class, () -> await(sync.refreshClans(List.of(40L))));  // writes' read-your-write reports the outage

        // while the DB was away another node changed things without us seeing any event
        DOWN.set(false);
        createClan(41, "Zeta", 1, TestRows.uuid(9), "Zed");
        await(sync.pollOnce());                                                       // recovery = full reload, not an incremental poll
        assertFalse(snapshot.get().stale());
        assertEquals(NodeState.READY, sync.state());
        assertTrue(snapshot.get().clan(41).isPresent());
        assertTrue(sync.inSync());
    }

    @Test
    void lastAppliedSeqBelowMinSeqForcesAFullReload() throws Exception {
        UUID a = TestRows.uuid(1);
        createClan(50, "Eta", 1, a, "Ana");
        await(sync.fullLoad());
        // rows appear with NO event (as if their events were trimmed away) and min_seq moves past our position
        await(db.tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(51, "Theta", 1, ClanState.ACTIVE, 1, TestRows.uuid(7)));
            tx.conn().createStatement().executeUpdate("DELETE FROM clan_events WHERE clan_id=51");
            daos.events().append(tx, 50, EventKind.CLAN, 1);
            tx.conn().createStatement().executeUpdate("INSERT INTO clan_meta(meta_key, meta_value) VALUES('min_seq', '" + (daos.events().maxSeq(tx) + 5) + "')");
            return null;
        }));
        assertTrue(snapshot.get().clan(51).isEmpty());
        await(sync.pollOnce());
        assertTrue(snapshot.get().clan(51).isPresent());
    }
}
