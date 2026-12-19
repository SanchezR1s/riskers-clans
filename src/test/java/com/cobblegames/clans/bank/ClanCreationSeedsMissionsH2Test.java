package com.cobblegames.clans.bank;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.mission.JsonMissionPool;
import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.week.DefaultMissionGenerator;
import com.cobblegames.clans.week.MissionGenerator;
import com.cobblegames.clans.week.WeekCalendar;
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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The create-clan saga step 3 gives the new clan the current week missions in the same transaction (no "Aun no hay misiones"). H2, real V001 schema. */
class ClanCreationSeedsMissionsH2Test {
    private static Connection conn;
    private static String schemaProblem;
    private static final long NOW = 1_700_000_000L;
    private static final String[] TABLES = {"clans", "clan_members", "clan_ledger", "clan_name_reservations", "clan_week_mission", "clan_events",
            "clan_cooldowns", "clan_audit", "clan_weeks", "clan_week_clan", "clan_settings"};

    private final Daos daos = JdbcDaos.create();

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_create_seed;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (InputStream in = ClanCreationSeedsMissionsH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                for (String stmt : SqlSplitter.split(new String(in.readAllBytes(), StandardCharsets.UTF_8))) {
                    try (Statement st = conn.createStatement()) { st.execute(stmt); }
                }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    @AfterAll
    static void close() throws SQLException {
        if (conn != null) conn.close();
    }

    @BeforeEach
    void clean() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        for (String t : TABLES) try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
    }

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
                T r = body.run(new Tx() {
                    @Override public Connection conn() { return conn; }
                    @Override public long now() { return NOW; }
                    @Override public String node() { return "n1"; }
                });
                conn.commit();
                return CompletableFuture.completedFuture(r);
            } catch (Throwable t) {
                try { conn.rollback(); } catch (SQLException ignored) { }
                return CompletableFuture.failedFuture(t);
            }
        }
    }

    private DefaultClanCreationService service(ServiceRegistry services, H2Database db) throws Exception {
        Path dir = Files.createTempDirectory("clans-create-seed");
        Files.writeString(dir.resolve("config.json"), "{\"nodeMode\":\"FULL\",\"nodeId\":\"t\"}", StandardCharsets.UTF_8);
        ConfigManager cm = new ConfigManager(dir);
        cm.loadInitial();
        SyncService sync = new SyncService() {
            @Override public CompletableFuture<Void> fullLoad() { return CompletableFuture.completedFuture(null); }
            @Override public void startPolling() { }
            @Override public CompletableFuture<Void> refreshClans(Collection<Long> ids) { return CompletableFuture.completedFuture(null); }
            @Override public boolean inSync() { return true; }
            @Override public NodeState state() { return NodeState.READY; }
        };
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) { }
        };
        EconomyPort econ = EconomyPort.unavailable();
        return new DefaultClanCreationService(db, daos, new SettingsHolder(), cm, new SnapshotHolder(), audit, econ,
                new PendingOps(db, daos, econ, sync, audit), services);
    }

    private long count(String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long create(DefaultClanCreationService svc, H2Database db, int n) throws Exception {
        UUID founder = new UUID(0L, n);
        PendingOps.CreateData d = new PendingOps.CreateData("Clan" + n, "clan" + n, "T" + n, "t" + n, "{}", "{}", "Fundador" + n, true);
        Actor a = new Actor(founder, "Fundador" + n, true, false);
        Result<PendingOps.Op> prep = db.tx(tx -> svc.prepare(tx, a, d, new SettingsHolder().get(), 0L)).get();
        PendingOps.Op op = ((Result.Ok<PendingOps.Op>) prep).value();
        db.tx(tx -> svc.applyCreate(tx, op)).get();
        return op.clanId;
    }

    @Test
    void newClanGetsTheCurrentWeekMissionsImmediately() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        services.put(MissionGenerator.class, new DefaultMissionGenerator());
        services.put(MissionPool.class, JsonMissionPool.of(JsonMissionPool.defaults()));
        H2Database db = new H2Database();
        DefaultClanCreationService svc = service(services, db);
        long id = create(svc, db, 1);
        int week = new WeekCalendar(java.time.ZoneId.of("America/Santiago")).weekIdOf(NOW);
        assertTrue(count("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=" + id + " AND week_id=" + week) >= 4);
        assertEquals(1L, count("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=" + id + " AND week_id=" + week + " AND type='GRAN_META'"));
        assertEquals(1L, count("SELECT COUNT(*) FROM clans WHERE id=" + id));
    }

    @Test
    void withoutTheMissionModuleTheClanIsStillCreated() throws Exception {
        H2Database db = new H2Database();
        DefaultClanCreationService svc = service(new ServiceRegistry(), db);
        long id = create(svc, db, 2);
        assertEquals(1L, count("SELECT COUNT(*) FROM clans WHERE id=" + id));
        assertEquals(0L, count("SELECT COUNT(*) FROM clan_week_mission"));
    }
}
