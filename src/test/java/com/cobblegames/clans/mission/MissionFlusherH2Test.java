package com.cobblegames.clans.mission;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.admin.DefaultAuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.JdbcDatabase;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.week.DefaultMissionGenerator;
import com.cobblegames.clans.week.WeekCalendar;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The flusher end to end on H2 (real DAOs, real V001 schema): authoritative caps, dedup, ambiguous commit retry, sealed weeks, lazy seeding. */
class MissionFlusherH2Test {
    private static final ZoneId CL = ZoneId.of("America/Santiago");
    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_events", "clan_ledger", "clan_weeks", "clan_week_clan",
            "clan_week_mission", "clan_week_member", "clan_progress_batches", "clan_event_dedup", "clan_prizes", "clan_jobs", "clan_settings",
            "clan_notices", "clan_audit", "clan_meta"};
    private static JdbcDataSource ds;
    private static String schemaProblem;

    private final WeekCalendar cal = new WeekCalendar(CL);
    private final Daos daos = JdbcDaos.create();
    private final DbClock clock = new DbClock();
    private final UUID alice = TestRows.uuid(1);
    private final UUID stranger = TestRows.uuid(99);
    private DbExecutor exec;
    private JdbcDatabase real;
    private FlakyDb db;
    private MissionCounters counters;
    private LongAdderMissionSink sink;
    private DefaultMissionFlusher flusher;
    private int week;

    /** Delegates to the real database; can commit a transaction and then report failure (ambiguous commit). */
    private final class FlakyDb implements Database {
        volatile boolean failAfterCommitOnce;

        @Override
        public <T> CompletableFuture<T> tx(TxBody<T> body) {
            CompletableFuture<T> f = real.tx(body);
            if (failAfterCommitOnce) {
                failAfterCommitOnce = false;
                return f.thenCompose(r -> CompletableFuture.<T>failedFuture(new SQLTransientConnectionException("link lost after commit")));
            }
            return f;
        }

        @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return real.read(body); }
        @Override public DbExecutor executor() { return real.executor(); }
        @Override public DbClock clock() { return real.clock(); }
        @Override public String nodeId() { return real.nodeId(); }
    }

    @BeforeAll
    static void schema() {
        try {
            ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:mission_flush;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (Connection c = ds.getConnection(); InputStream in = MissionFlusherH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                for (String stmt : SqlSplitter.split(new String(in.readAllBytes(), StandardCharsets.UTF_8))) {
                    try (Statement st = c.createStatement()) { st.execute(stmt); }
                }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        try (Connection c = ds.getConnection()) {
            for (String t : TABLES) try (Statement st = c.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        long now = LocalDateTime.of(2026, 10, 21, 12, 0).atZone(CL).toEpochSecond();       // Wednesday noon
        clock.setOffsetForTest(now * 1000L - System.currentTimeMillis());
        week = cal.weekIdOf(now);
        exec = new DbExecutor();
        real = new JdbcDatabase(ds, exec, clock, "survival");
        db = new FlakyDb();
        real.tx(tx -> {
            daos.weeks().upsertWeek(tx, new WeekRow(week, "[]", "OPEN", cal.startOf(week), 0L, 0L));
            daos.clans().insertWithId(tx, TestRows.clan(1, "Alfa", 1, ClanState.ACTIVE, 1, alice));
            daos.members().insert(tx, TestRows.member(alice, 1, ClanRole.LEADER, 1000L, "Alice"));
            daos.weeks().insertMissions(tx, List.of(new MissionRow(1, week, 0, MissionType.GRAN_META, 1000, 0, 0),
                    new MissionRow(1, week, 1, MissionType.CAPTURADORES, 500, 0, 2),
                    new MissionRow(1, week, 2, MissionType.DUELISTAS, 100, 0, 5)));
            return null;
        }).get();
        Map<UUID, PlayerClanView> players = new HashMap<>();
        players.put(alice, new PlayerClanView(alice, 1L, ClanRole.LEADER, TagRender.EMPTY, 1L));
        players.put(stranger, new PlayerClanView(stranger, 1L, ClanRole.MEMBER, TagRender.EMPTY, 1L));   // in the snapshot but not in the DB
        ClanView cv = new ClanView(1L, "Alfa", TagRender.EMPTY, ClanState.ACTIVE, 1, 0L, 10, 1, 0L, 0L, alice, "Alice", Recruiting.OPEN, "", 0,
                Division.BRONZE, 0, 0L, List.of(), List.of(alice), 1L);
        SnapshotHolder snapshot = new SnapshotHolder();
        snapshot.publish(new ClanSnapshot(players, Map.of(1L, cv), Map.of(), List.of(), 1L, 0L, false));
        JsonMissionPool pool = JsonMissionPool.of(JsonMissionPool.defaults());
        counters = new MissionCounters();
        TokenBuckets buckets = new TokenBuckets();
        SettingsHolder settings = new SettingsHolder();
        sink = new LongAdderMissionSink(snapshot, settings, pool, cal, clock, counters, buckets);
        ServiceRegistry services = new ServiceRegistry();
        services.put(com.cobblegames.clans.week.MissionGenerator.class, new DefaultMissionGenerator());
        flusher = new DefaultMissionFlusher(db, daos, counters, buckets, settings, pool, cal, services, new DefaultAuditLog(real, daos.audit()), "boot-1");
    }

    @AfterEach
    void tearDown() {
        if (exec != null) exec.close();
    }

    private long scalar(String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long memberPoints() throws Exception { return scalar("SELECT COALESCE(SUM(points),0) FROM clan_week_member WHERE week_id=" + week); }

    private long progress(String type) throws Exception {
        return scalar("SELECT COALESCE(SUM(progress),0) FROM clan_week_mission WHERE clan_id=1 AND week_id=" + week + " AND type='" + type + "'");
    }

    @Test
    void flushAppliesPointsToMemberAndMissionsAndWritesOneProgressEvent() throws Exception {
        for (int i = 0; i < 5; i++) sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        assertEquals(1, flusher.flushNow().get());
        assertEquals(10L, memberPoints());                                    // 5 captures x 2 PtC
        assertEquals(10L, progress("CAPTURADORES"));
        assertEquals(10L, progress("GRAN_META"));                             // the Gran Meta follows every type
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_progress_batches WHERE node='survival' AND boot_id='boot-1'"));
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_events WHERE kind='PROGRESS' AND clan_id=1"));
        // a second flush right away has nothing to do and writes no event
        assertEquals(0, flusher.flushNow().get());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_events WHERE kind='PROGRESS' AND clan_id=1"));
    }

    @Test
    void progressEventsAreCoalescedPerThirtySecondsButNeverLost() throws Exception {
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        flusher.flushNow().get();
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        flusher.flushNow().get();                                             // inside the 30 s window: data written, event deferred
        assertEquals(4L, memberPoints());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_events WHERE kind='PROGRESS' AND clan_id=1"));
        // 31 seconds later the dirty clan gets its event even though nothing new happened
        clock.setOffsetForTest(clock.nowMillis() + 31_000L - System.currentTimeMillis());
        flusher.flushNow().get();
        assertEquals(2L, scalar("SELECT COUNT(*) FROM clan_events WHERE kind='PROGRESS' AND clan_id=1"));
    }

    @Test
    void personCapIsEnforcedInSqlAndSurvivesSeveralFlushes() throws Exception {
        sink.recordExternal(alice, MissionType.DUELISTAS, 20, 0L, "test");
        flusher.flushNow().get();
        sink.recordExternal(alice, MissionType.DUELISTAS, 20, 0L, "test");
        flusher.flushNow().get();
        assertEquals(25L, progress("DUELISTAS"));                             // perPersonWeekCap of DUELISTAS = 25
        assertEquals(25L, memberPoints());
    }

    @Test
    void dedupKeysCountOnlyOnceAcrossFlushes() throws Exception {
        UUID egg = UUID.randomUUID();
        sink.record(alice, MissionType.CRIADORES, 1, DedupKeys.of(egg));
        flusher.flushNow().get();
        // a second node (or a restart) reports the same egg: the local filter is gone, SQL still says no
        MissionCounters other = new MissionCounters();
        other.offerDedup(new MissionCounters.DedupEvent(alice, 1L, week, MissionType.CRIADORES, 6L, DedupKeys.of(egg), "CRIADORES"));
        DefaultMissionFlusher f2 = new DefaultMissionFlusher(db, daos, other, new TokenBuckets(), new SettingsHolder(), JsonMissionPool.of(JsonMissionPool.defaults()),
                cal, new ServiceRegistry(), null, "boot-2");
        assertEquals(0, f2.flushNow().get());
        assertEquals(6L, memberPoints());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_event_dedup"));
    }

    @Test
    void anAmbiguousCommitIsRetriedWithoutCountingTwice() throws Exception {
        for (int i = 0; i < 3; i++) sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        db.failAfterCommitOnce = true;
        assertEquals(0, flusher.flushNow().get());                           // reported as failed although the DB committed
        assertEquals(6L, memberPoints());
        assertEquals(0, flusher.flushNow().get());                           // retry of the SAME batch: markBatch says already applied
        assertEquals(6L, memberPoints());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_progress_batches"));
        // new events after the recovery flow normally
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        assertEquals(1, flusher.flushNow().get());
        assertEquals(8L, memberPoints());
    }

    @Test
    void deltasForASealedWeekAreDroppedAndAudited() throws Exception {
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        real.tx(tx -> {
            daos.weeks().upsertWeek(tx, new WeekRow(week, "[]", "SEALED", cal.startOf(week), 0L, tx.now()));
            return null;
        }).get();
        flusher.flushNow().get();
        assertEquals(0L, memberPoints());
        assertEquals(0L, progress("CAPTURADORES"));
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='late_delta_dropped'"));
    }

    @Test
    void playersThatAreNotMembersInTheDatabaseAreDropped() throws Exception {
        sink.record(stranger, MissionType.CAPTURADORES, 1, 0L);              // the snapshot thinks he is in the clan, the DB does not
        flusher.flushNow().get();
        assertEquals(0L, memberPoints());
    }

    @Test
    void aClanWithoutMissionsGetsThemLazilyForTheCurrentWeek() throws Exception {
        real.tx(tx -> {
            try (Statement st = tx.conn().createStatement()) { st.execute("DELETE FROM clan_week_mission"); }
            return null;
        }).get();
        sink.record(alice, MissionType.CAPTURADORES, 5, 0L);
        flusher.flushNow().get();
        assertTrue(scalar("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=1 AND week_id=" + week) >= 4);
        assertEquals(10L, progress("GRAN_META"));                              // the seeded set may not contain captures, the Gran Meta always follows
        assertEquals(10L, memberPoints());
    }

    private void deleteMissions() throws Exception {
        real.tx(tx -> {
            try (Statement st = tx.conn().createStatement()) { st.execute("DELETE FROM clan_week_mission"); }
            return null;
        }).get();
    }

    @Test
    void sweepGivesMissionsToAClanCreatedAfterTheWeekOpenedWithoutAnyEvent() throws Exception {
        deleteMissions();
        assertEquals(1, flusher.seedSweepNow().get());
        assertTrue(scalar("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=1 AND week_id=" + week) >= 4);
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=1 AND week_id=" + week + " AND type='GRAN_META'"));
        assertEquals(0, flusher.seedSweepNow().get());                         // idempotent: nothing left to seed
    }

    @Test
    void sweepLeavesClansThatAlreadyHaveMissionsAndSealedWeeksAlone() throws Exception {
        assertEquals(0, flusher.seedSweepNow().get());
        assertEquals(3L, scalar("SELECT COUNT(*) FROM clan_week_mission WHERE clan_id=1 AND week_id=" + week));
        deleteMissions();
        real.tx(tx -> {
            daos.weeks().upsertWeek(tx, new WeekRow(week, "[]", "SEALED", cal.startOf(week), 0L, tx.now()));
            return null;
        }).get();
        assertEquals(0, flusher.seedSweepNow().get());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_week_mission"));
    }

    @Test
    void aMissingCurrentWeekRowIsCreatedOnTheFly() throws Exception {
        real.tx(tx -> {
            try (Statement st = tx.conn().createStatement()) { st.execute("DELETE FROM clan_weeks"); }
            return null;
        }).get();
        sink.record(alice, MissionType.CAPTURADORES, 1, 0L);
        flusher.flushNow().get();
        assertEquals("OPEN", real.read(tx -> daos.weeks().week(tx, week).orElseThrow().status()).get());
        assertEquals(2L, memberPoints());
    }
}
