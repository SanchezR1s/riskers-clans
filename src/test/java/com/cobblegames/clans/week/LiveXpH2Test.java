package com.cobblegames.clans.week;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.JdbcDatabase;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.mission.JsonMissionPool;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.prize.DefaultPrizeService;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.tax.TaxEngine;
import com.cobblegames.clans.tax.TaxOutcome;
import com.cobblegames.clans.xp.DefaultLiveXpService;
import com.cobblegames.clans.xp.LiveXp;
import com.cobblegames.clans.xp.LiveXpService;
import com.cobblegames.clans.xp.LiveXpState;
import com.google.gson.JsonObject;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Real-time clan XP (0.1.6) against H2 in MariaDB mode with the real V001 schema and the real Jdbc DAOs: idempotent reconcile, the version gate,
 * the 600 cap, the seal fence, two nodes racing, the sweep, mid-week leavers, the Monday top-up (no double count), the flag-off close, revert and
 * the verificar / corregir repair of a 0.1.5 style close.
 */
class LiveXpH2Test {
    private static final int W = 20261019;
    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_cooldowns", "clan_invites", "clan_requests",
            "clan_events", "clan_meta", "clan_ledger", "clan_weeks", "clan_week_clan", "clan_week_mission", "clan_week_member",
            "clan_progress_batches", "clan_event_dedup", "clan_prizes", "clan_jobs", "clan_settings", "clan_notices",
            "clan_name_reservations", "clan_bans", "clan_audit", "clan_nodes"};

    private static JdbcDataSource ds;
    private static String schemaProblem;

    private final WeekCalendar cal = new WeekCalendar(ZoneId.of("America/Santiago"));
    private final Daos daos = JdbcDaos.create();
    private final DbClock clock = new DbClock();
    private DbExecutor exec;
    private JdbcDatabase db;
    private final SettingsHolder settings = new SettingsHolder();
    private DefaultWeeklyService weekly;
    private DefaultLiveXpService live;

    @BeforeAll
    static void schema() {
        try {
            ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:live_xp;MODE=MariaDB;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            try (Connection c = ds.getConnection(); InputStream in = LiveXpH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String stmt : SqlSplitter.split(sql)) {
                    try (Statement st = c.createStatement()) { st.execute(stmt); }
                }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    private static UUID u(int clan, int n) { return TestRows.uuid(clan * 100 + n); }

    private void setNow(long epoch) { clock.setOffsetForTest(epoch * 1000L - System.currentTimeMillis()); }

    private long midWeek() { return cal.startOf(W) + 3 * 86_400L; }

    private void publish(boolean enabled) {
        Map<String, String> m = new HashMap<>();
        m.put("xpLiveEnabled", Boolean.toString(enabled));
        settings.publish(new ClanSettings(m));
        try { db.tx(tx -> { daos.settings().set(tx, "xpLiveEnabled", Boolean.toString(enabled)); return null; }).get(); }   // the DB mirrors the holder
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        LiveXpState.reset();
        try (Connection c = ds.getConnection()) {
            for (String t : TABLES) try (Statement st = c.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        setNow(midWeek());
        exec = new DbExecutor();
        db = new JdbcDatabase(ds, exec, clock, "survival");
        publish(true);
        ServiceRegistry services = new ServiceRegistry();
        services.put(com.cobblegames.clans.admin.AuditLog.class, new com.cobblegames.clans.admin.DefaultAuditLog(db, daos.audit()));
        services.put(PrizeService.class, new DefaultPrizeService(db, daos, settings, null));
        services.put(TaxEngine.class, new TaxEngine() {
            @Override public TaxOutcome closeWeek(com.cobblegames.clans.db.Tx tx, long clanId, int weekT, long ownerEpoch, boolean dryRun) { return TaxOutcome.PAID; }
            @Override public CompletableFuture<Result<Ack>> payCurrentWeek(Actor a) { return CompletableFuture.completedFuture(Result.ok(Ack.OK)); }
            @Override public CompletableFuture<Result<Ack>> pauseTax(Actor a) { return CompletableFuture.completedFuture(Result.ok(Ack.OK)); }
            @Override public long projected(ClanRow clan, int currentMembers, ClanSettings s) { return 0; }
        });
        DefaultMissionGenerator gen = new DefaultMissionGenerator();
        JsonMissionPool pool = JsonMissionPool.of(JsonMissionPool.defaults());
        List<CloseStepHandler> steps = List.of(new S1SealStep(daos, cal), new S2SettleStep(daos, cal), new S3PrizesStep(daos),
                new S4TaxStep(daos, cal), new S5TransitionsStep(daos), new S6GenerateStep(daos, cal, gen, pool), new S7NotifyStep(daos, cal));
        weekly = new DefaultWeeklyService(db, daos, settings, cal, services, steps, gen, pool);
        live = new DefaultLiveXpService(db, daos, settings, cal, "survival", true, true, () -> false);
        seed();
    }

    @AfterEach
    void tearDown() {
        LiveXpState.reset();
        if (weekly != null) weekly.stop();
        if (exec != null) exec.close();
    }

    /** 2 level-1 clans of 3 qualified members (300 PtC each); 3 of 4 missions complete (GRAN_META, CAPTURADORES, ENTRENADORES). Both full nodes on 0.1.6. */
    private void seed() throws Exception {
        db.tx(tx -> {
            long start = cal.startOf(W);
            daos.weeks().upsertWeek(tx, new WeekRow(W, "[]", "OPEN", start, 0L, 0L));
            daos.nodes().heartbeat(tx, new NodeRow("survival", "0.1.6", 3, "", 0));
            daos.nodes().heartbeat(tx, new NodeRow("survival2", "0.1.6", 3, "", 0));
            daos.nodes().heartbeat(tx, new NodeRow("lobby", "0.1.5", 3, "", 0));          // a display node on the old jar must never matter
            for (int clan = 1; clan <= 2; clan++) {
                daos.clans().insertWithId(tx, TestRows.clan(clan, "Clan" + clan, 1, ClanState.ACTIVE, 1, u(clan, 0)));
                daos.weeks().upsertClanWeek(tx, new ClanWeekRow(W, clan, com.cobblegames.clans.model.Division.BRONZE, 3, 0L, 0.0, 0, 0L, "{}"));
                for (int m = 0; m < 3; m++) {
                    UUID id = u(clan, m);
                    daos.members().insert(tx, TestRows.member(id, clan, m == 0 ? ClanRole.LEADER : ClanRole.MEMBER, 1000L, "P" + clan + m));
                    daos.players().touch(tx, id, "P" + clan + m, true, 40_000L);
                    daos.weeks().upsertMemberWeek(tx, TestRows.weekMember(clan, W, id, 300, "{\"CAPTURADORES\":240,\"ENTRENADORES\":60}"));
                }
                daos.weeks().insertMissions(tx, List.of(
                        new MissionRow(clan, W, 0, MissionType.GRAN_META, 100, 100, 0),
                        new MissionRow(clan, W, 1, MissionType.CAPTURADORES, 50, 50, 2),
                        new MissionRow(clan, W, 2, MissionType.ENTRENADORES, 50, 50, 3),
                        new MissionRow(clan, W, 3, MissionType.CRIADORES, 50, 10, 6)));
            }
            return null;
        }).get();
    }

    // ------------------------------------------------------------------ helpers

    private long scalar(String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void exec(String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) { st.execute(sql); }
    }

    private ClanRow clan(long id) throws Exception { return db.read(tx -> daos.clans().byId(tx, id).orElseThrow()).get(); }

    private LiveXp.Ledger ledger(long clan) throws Exception {
        return db.read(tx -> LiveXp.parse(WeekJson.obj(daos.weeks().clanWeek(tx, W, clan).orElseThrow().resultJson()))).get();
    }

    private LiveXpService.Outcome reconcile(long clan) throws Exception { return live.reconcile(clan, W).get(10, TimeUnit.SECONDS); }

    /** Fresh service (gate not cached). */
    private void freshService() { live = new DefaultLiveXpService(db, daos, settings, cal, "survival", true, true, () -> false); }

    private void closeWeekNow() throws Exception {
        setNow(cal.closeAt(W) + 300);
        assertTrue(weekly.closeWeek(W));
    }

    private long expectedWeeklyXp(long clanId, long ptcXp) throws Exception {
        ClanRow c = clan(clanId);
        ClanWeekRow cw = db.read(tx -> daos.weeks().clanWeek(tx, W, clanId).orElseThrow()).get();
        List<MissionRow> ms = db.read(tx -> daos.weeks().missions(tx, clanId, W)).get();
        boolean placed = cw.rankPos() >= 1 && cw.rankPos() <= 3 && cw.score() > 0;
        return XpMath.weeklyXp(settings.get(), ptcXp, XpMath.tally(ms), placed ? cw.rankPos() : 0, false, c.streak());
    }

    // ------------------------------------------------------------------ reconcile

    @Test
    void creditsMissionsAndQualifiedMembersExactlyOnce() throws Exception {
        LiveXpService.Outcome o = reconcile(1);
        assertEquals("OK", o.status());
        assertEquals(3 * 150 + 3 * 300, o.delta());                                  // 3 complete missions + 3 members x 300
        assertEquals(1350L, clan(1).xp());
        assertEquals(1350L, ledger(1).t());
        assertEquals(150L, ledger(1).m().get("CAPTURADORES"));
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE' AND clan_id=1"));
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_events WHERE clan_id=1 AND kind='BANK'"));
        long version = clan(1).version();
        // again, and from a "second node" service: nothing more
        assertFalse(reconcile(1).credited());
        freshService();
        assertFalse(reconcile(1).credited());
        assertEquals(1350L, clan(1).xp());
        assertEquals(version, clan(1).version());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE' AND clan_id=1"));
        assertEquals(0L, clan(2).xp());                                              // other clans untouched
    }

    @Test
    void flagOffWritesNothing() throws Exception {
        publish(false);
        freshService();
        assertFalse(reconcile(1).credited());
        assertEquals(0L, clan(1).xp());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_audit"));
        assertTrue(ledger(1).m().isEmpty());
        assertFalse(db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow().resultJson()).get().contains("liveXp"));
    }

    @Test
    void gateBlocksWhenAListedNodeIsOldOrMissing() throws Exception {
        exec("UPDATE clan_nodes SET version='0.1.5' WHERE node='survival2'");
        freshService();
        assertEquals("compuerta cerrada", reconcile(1).status());
        assertEquals(0L, clan(1).xp());
        exec("UPDATE clan_nodes SET version='0.1.6' WHERE node='survival2'");
        exec("DELETE FROM clan_nodes WHERE node='survival2'");
        freshService();
        assertEquals("compuerta cerrada", reconcile(1).status());
        // the owner removes the missing node from the list: open (a deliberate, audited setting change)
        Map<String, String> m = new HashMap<>();
        m.put("xpLiveEnabled", "true");
        m.put("xpLiveFullNodes", "survival");
        settings.publish(new ClanSettings(m));
        freshService();
        assertTrue(reconcile(1).credited());
        // the display node on 0.1.5 never mattered
        assertEquals("0.1.5", db.read(tx -> daos.nodes().all(tx).stream().filter(n -> n.node().equals("lobby")).findFirst().orElseThrow().version()).get());
    }

    @Test
    void memberXpGrowsToTheCapAndStops() throws Exception {
        exec("UPDATE clan_week_member SET points=100, points_by_type='{\"CAPTURADORES\":40}' WHERE clan_id=1");   // under the 200 PtC goal: nobody qualifies yet
        LiveXpService.Outcome first = reconcile(1);
        assertEquals(450L, first.delta());                                           // only the missions
        exec("UPDATE clan_week_member SET points=300, points_by_type='{\"CAPTURADORES\":240,\"ENTRENADORES\":60}' WHERE uuid='" + u(1, 1) + "'");
        assertEquals(300L, reconcile(1).delta());                                    // qualifies: its whole 300 at once
        exec("UPDATE clan_week_member SET points=450, points_by_type='{\"CAPTURADORES\":390,\"ENTRENADORES\":60}' WHERE uuid='" + u(1, 1) + "'");
        assertEquals(150L, reconcile(1).delta());                                    // growth only
        exec("UPDATE clan_week_member SET points=900, points_by_type='{\"CAPTURADORES\":840,\"ENTRENADORES\":60}' WHERE uuid='" + u(1, 1) + "'");
        assertEquals(150L, reconcile(1).delta());                                    // 450 -> 600 cap
        exec("UPDATE clan_week_member SET points=1500, points_by_type='{\"CAPTURADORES\":1440,\"ENTRENADORES\":60}' WHERE uuid='" + u(1, 1) + "'");
        assertFalse(reconcile(1).credited());                                        // stopped at 600
        assertEquals(600L, ledger(1).p().get(u(1, 1).toString()));
    }

    @Test
    void ineligibleStatesEarnNothing() throws Exception {
        exec("UPDATE clans SET state='GRACE' WHERE id=1");
        assertEquals("clan no activo", reconcile(1).status());
        exec("UPDATE clans SET state='ACTIVE', xp_applied_week=" + W + " WHERE id=1");
        assertEquals("semana ya pagada", reconcile(1).status());
        exec("UPDATE clans SET xp_applied_week=0 WHERE id=1");
        Map<String, String> m = new HashMap<>();
        m.put("xpLiveEnabled", "true");
        m.put("frozen_all", "true");
        settings.publish(new ClanSettings(m));
        assertEquals("congelado", reconcile(1).status());
        publish(true);
        exec("UPDATE clan_weeks SET status='SEALED' WHERE week_id=" + W);
        assertEquals("semana no abierta", reconcile(1).status());
        exec("UPDATE clan_weeks SET status='OPEN' WHERE week_id=" + W);
        assertEquals(0L, clan(1).xp());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE'"));
    }

    @Test
    void neverCreditsAnotherWeek_andOnlyCreatesTheRowOfAClanThatHasMissions() throws Exception {
        // points flushed with the previous week id in the 00:00..S6 window
        assertEquals("semana no vigente", live.reconcile(1, cal.previous(W)).get().status());
        exec("DELETE FROM clan_week_clan");
        // clan 2 has no missions for the week: its row is NOT invented
        exec("DELETE FROM clan_week_mission WHERE clan_id=2");
        assertEquals("sin fila de semana", reconcile(2).status());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_week_clan WHERE clan_id=2"));
        assertEquals(0L, clan(2).xp());
        // clan 1 was founded after the last S6: missions but no row -> the row is created and the credit arrives at once
        assertEquals("OK", reconcile(1).status());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_week_clan WHERE clan_id=1 AND week_id=" + W));
        assertEquals(0L, scalar("SELECT member_snapshot_n FROM clan_week_clan WHERE clan_id=1"));
        assertEquals(1350L, clan(1).xp());
        assertEquals(1350L, ledger(1).t());
        assertEquals("sin cambios", reconcile(1).status());
        assertEquals(1350L, clan(1).xp());
    }

    @Test
    void theCloseAfterARowCreatedByReconcilePaysExactlyTheNoLiveTotal() throws Exception {
        exec("DELETE FROM clan_week_clan WHERE clan_id=1");
        assertEquals("OK", reconcile(1).status());
        assertEquals(1350L, clan(1).xp());
        closeWeekNow();
        assertEquals(expectedWeeklyXp(1, 900), clan(1).xp());
    }

    @Test
    void twoNodesRacingCreditOnce() throws Exception {
        DbExecutor exec2 = new DbExecutor();
        try {
            JdbcDatabase db2 = new JdbcDatabase(ds, exec2, clock, "survival2");
            DefaultLiveXpService other = new DefaultLiveXpService(db2, daos, settings, cal, "survival2", true, true, () -> false);
            for (int round = 0; round < 3; round++) {
                CompletableFuture<LiveXpService.Outcome> a = live.reconcile(1, W);
                CompletableFuture<LiveXpService.Outcome> b = other.reconcile(1, W);
                CompletableFuture.allOf(a, b).get(20, TimeUnit.SECONDS);
            }
            assertEquals(1350L, clan(1).xp());
            assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE' AND clan_id=1"));
        } finally {
            exec2.close();
        }
    }

    @Test
    void theSealWaitsForAReconcileAndNothingIsCreditedAfterwards() throws Exception {
        DbExecutor exec2 = new DbExecutor();
        try {
            JdbcDatabase db2 = new JdbcDatabase(ds, exec2, clock, "survival2");
            CountDownLatch inside = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CompletableFuture<LiveXpService.Outcome> holder = db.tx(tx -> {
                LiveXpService.Outcome o = live.reconcileTx(tx, 1, W);     // clan lock + week fence held from here
                inside.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return o;
            });
            assertTrue(inside.await(10, TimeUnit.SECONDS));
            CompletableFuture<Void> seal = db2.tx(tx -> {
                daos.weeks().upsertWeek(tx, new WeekRow(W, "[]", "SEALED", cal.startOf(W), 0L, tx.now()));
                return null;
            });
            Thread.sleep(400);
            assertFalse(seal.isDone(), "S1 must wait for the reconcile holding the week row");
            release.countDown();
            assertTrue(holder.get(10, TimeUnit.SECONDS).credited());
            seal.get(10, TimeUnit.SECONDS);
            assertEquals("SEALED", db.read(tx -> daos.weeks().week(tx, W).orElseThrow().status()).get());
            exec("UPDATE clan_week_member SET points=900 WHERE clan_id=1");
            assertEquals("semana no abierta", reconcile(1).status());
            assertEquals(1350L, clan(1).xp());
        } finally {
            exec2.close();
        }
    }

    @Test
    void flusherHookTriggersTheReconcile() throws Exception {
        LiveXpState.set(true, "");
        live.onProgress(List.of(new LiveXpService.Pair(1, W)));
        for (int i = 0; i < 4; i++) exec.submit(() -> 0).get();
        assertEquals(1350L, clan(1).xp());
        assertEquals(1350L, LiveXpState.liveWeek(1));
    }

    @Test
    void sweepCreditsProgressWrittenBySql_andSkipsUnchangedClansWithoutLocks() throws Exception {
        assertEquals(2, live.sweep(true).get(20, TimeUnit.SECONDS));                  // 0.1.5 style data (SQL only) credited by the sweep
        assertEquals(1350L, clan(2).xp());
        // unchanged now: a foreign transaction holds the clan row lock; the sweep must not even try to take it
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SELECT id FROM clans WHERE id=1 FOR UPDATE");
                assertEquals(0, live.sweep(false).get(5, TimeUnit.SECONDS));
            }
            c.rollback();
        }
        // a change is picked up by the next change-driven sweep
        exec("UPDATE clan_week_member SET points=450, points_by_type='{\"CAPTURADORES\":390,\"ENTRENADORES\":60}' WHERE uuid='" + u(1, 2) + "'");
        assertEquals(1, live.sweep(false).get(20, TimeUnit.SECONDS));
        assertEquals(1500L, clan(1).xp());
    }

    // ------------------------------------------------------------------ DAO guarantees

    @Test
    void daoPreservesTheLedgerFromStaleWriters() throws Exception {
        reconcile(1);
        long before = ledger(1).t();
        // a writer that read the row BEFORE the credit and writes it back (S2 / tax / S6 style) cannot erase or roll the ledger back
        db.tx(tx -> {
            daos.weeks().upsertClanWeek(tx, new ClanWeekRow(W, 1, com.cobblegames.clans.model.Division.SILVER, 3, 777L, 5.0, 2, 0L, "{\"qualified\":3}"));
            return null;
        }).get();
        assertEquals(before, ledger(1).t());
        ClanWeekRow row = db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow()).get();
        assertEquals(777L, row.taxDue());
        assertTrue(row.resultJson().contains("\"qualified\":3"));
        // a writer that carries a DIFFERENT (stale) liveXp is ignored too
        db.tx(tx -> {
            daos.weeks().upsertClanWeek(tx, new ClanWeekRow(W, 1, row.division(), 3, 777L, 5.0, 2, 0L, "{\"liveXp\":{\"t\":5,\"m\":{},\"p\":{}}}"));
            return null;
        }).get();
        assertEquals(before, ledger(1).t());
        // mergeResultJson / setLiveXp keep foreign keys
        JsonObject patch = new JsonObject();
        patch.addProperty("notified", true);
        patch.add("liveXp", new JsonObject());
        db.tx(tx -> daos.weeks().mergeResultJson(tx, W, 1, patch)).get();
        assertEquals(before, ledger(1).t());
        assertTrue(db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow().resultJson()).get().contains("notified"));
        db.tx(tx -> daos.weeks().setLiveXp(tx, W, 1, new LiveXp.Ledger(9, Map.of(), Map.of(), false).toJson())).get();
        assertEquals(9L, ledger(1).t());
        assertTrue(db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow().resultJson()).get().contains("notified"));
    }

    @Test
    void addXpIncrementsXpAndVersion() throws Exception {
        long v = clan(1).version();
        db.tx(tx -> { daos.clans().addXp(tx, 1, 40); return null; }).get();
        assertEquals(40L, clan(1).xp());
        assertEquals(v + 1, clan(1).version());
        db.tx(tx -> { daos.clans().addXp(tx, 1, -15); return null; }).get();
        assertEquals(25L, clan(1).xp());
    }

    // ------------------------------------------------------------------ the close

    @Test
    void flagOffCloseIsTheFormerClose() throws Exception {
        publish(false);
        freshService();
        assertFalse(reconcile(1).credited());
        closeWeekNow();
        assertEquals(expectedWeeklyXp(1, 900), clan(1).xp());
        assertEquals(W, clan(1).xpAppliedWeek());
        assertFalse(db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow().resultJson()).get().contains("liveXp"));
        String prize = db.read(tx -> daos.audit().byClanAction(tx, 1, "week_prize", 1).get(0).detailJson()).get();
        assertFalse(prize.contains("live"), prize);                                  // audit row identical in shape to 0.1.5
    }

    @Test
    void mondayTopUpEqualsTheNoLiveTotalAndNeverDoubleCounts() throws Exception {
        assertEquals(1350L, reconcile(1).total());
        closeWeekNow();
        assertEquals(expectedWeeklyXp(1, 900), clan(1).xp(), "live + Monday must equal the 0.1.5 total for the same data");
        assertEquals(1350L, ledger(1).t());                                          // S2/S3/S6/S7 kept the ledger
        assertTrue(db.read(tx -> daos.weeks().clanWeek(tx, W, 1).orElseThrow().resultJson()).get().contains("ptcMembers"));
        String prize = db.read(tx -> daos.audit().byClanAction(tx, 1, "week_prize", 1).get(0).detailJson()).get();
        assertTrue(prize.contains("\"live\":1350"), prize);
        // the whole close again (lost markers): pays nothing more
        long xp = clan(1).xp();
        exec("UPDATE clan_jobs SET state='PENDING', lease_until=0");
        exec("UPDATE clan_weeks SET status='SEALED' WHERE week_id=" + W);
        assertTrue(weekly.closeWeek(W));
        assertEquals(xp, clan(1).xp());
        // verificar: clean
        assertTrue(live.verificar(W).get().stream().anyMatch(l -> l.startsWith("OK")));
        // the clan without live credit closes as always
        assertEquals(expectedWeeklyXp(2, 900), clan(2).xp());
    }

    @Test
    void aLeaverKeepsWhatWasEarnedLive() throws Exception {
        reconcile(1);
        exec("DELETE FROM clan_members WHERE uuid='" + u(1, 2) + "'");
        closeWeekNow();
        // 0.1.5 would pay 600 PtC XP (the leaver no longer qualifies); the leaver's 300 live XP stay: 900
        assertEquals(expectedWeeklyXp(1, 900), clan(1).xp());
    }

    @Test
    void loweredSettingsAndUncompletedMissionsNeverMakeMondayNegative() throws Exception {
        reconcile(1);
        Map<String, String> m = new HashMap<>();
        m.put("xpLiveEnabled", "true");
        m.put("xpPerMission", "10");
        settings.publish(new ClanSettings(m));
        exec("UPDATE clan_week_mission SET progress=0 WHERE clan_id=1 AND type='CAPTURADORES'");   // credited, then no longer complete
        closeWeekNow();
        assertTrue(clan(1).xp() >= 1350L, "live credit is never clawed back, xp=" + clan(1).xp());
        String prize = db.read(tx -> daos.audit().byClanAction(tx, 1, "week_prize", 1).get(0).detailJson()).get();
        assertTrue(prize.contains("\"live\":1350"), prize);
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_audit WHERE clan_id=1 AND action='XP_CLAMP'"));
    }

    @Test
    void anOldStyleCloseDoubleCountsAndVerificarCorregirRepairIt() throws Exception {
        reconcile(1);
        long live1 = clan(1).xp();                                                  // 1350
        setNow(cal.closeAt(W) + 300);
        // emulate a 0.1.5 FULL node closing the week: it adds the full weeklyXp, writes the marker and a week_prize row without "live"
        long total = XpMath.weeklyXp(settings.get(), 900, XpMath.tally(db.read(tx -> daos.weeks().missions(tx, 1, W)).get()), 0, false, 1);
        db.tx(tx -> {
            daos.clans().addXp(tx, 1, total);
            try (var ps = tx.conn().prepareStatement("UPDATE clans SET xp_applied_week=? WHERE id=1")) { ps.setInt(1, W); ps.executeUpdate(); }
            daos.audit().append(tx, new AuditEntry(0L, 0L, "old", new UUID(0, 0), ActorKind.SYSTEM, 1L, "week_prize", "{\"week\":" + W + ",\"xp\":" + total + "}"));
            return null;
        }).get();
        assertEquals(live1 + total, clan(1).xp());                                    // the double count the mitigations exist for
        assertTrue(live.verificar(W).get().stream().anyMatch(l -> l.contains("DOBLE CONTEO")));
        long dry = clan(1).xp();
        assertTrue(live.corregir(W, false).get().stream().anyMatch(l -> l.contains("-> " + total)));
        assertEquals(dry, clan(1).xp());                                              // dry run changes nothing
        live.corregir(W, true).get();
        assertEquals(total, clan(1).xp());
        assertTrue(live.verificar(W).get().stream().noneMatch(l -> l.contains("-> DOBLE")));
        live.corregir(W, true).get();                                                 // idempotent
        assertEquals(total, clan(1).xp());
    }

    // ------------------------------------------------------------------ revert

    @Test
    void revertRefusesWithTheFlagOn_dryRunChangesNothing_floorsAtTheLevel() throws Exception {
        exec("UPDATE clans SET level=2, xp=1000 WHERE id=1");                      // level 2 needs 2000
        reconcile(1);
        assertEquals(2350L, clan(1).xp());
        assertTrue(live.revertir(W, 0, true).get().get(0).startsWith("Rechazado"));
        publish(false);
        List<String> dry = live.revertir(W, 0, false).get();
        assertEquals(2350L, clan(1).xp());
        assertTrue(dry.stream().anyMatch(l -> l.contains("2350 -> 2000") && l.contains("AVISO")), dry.toString());
        live.revertir(W, 1, true).get();
        assertEquals(2000L, clan(1).xp());                                           // level kept, shortfall reported
        assertTrue(ledger(1).revoked());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE_REVERT'"));
        // a revoked ledger is ignored by reconcile ...
        publish(true);
        freshService();
        assertEquals("revocado", reconcile(1).status());
        // ... and by the close (0.1.5 total, nothing subtracted)
        closeWeekNow();
        assertEquals(2000L + expectedWeeklyXp(1, 900), clan(1).xp());
    }

    @Test
    void revertRefusesAfterTheCloseAlreadyNettedTheCredit() throws Exception {
        reconcile(1);
        closeWeekNow();
        publish(false);
        long xp = clan(1).xp();
        assertTrue(live.revertir(W, 1, true).get().stream().anyMatch(l -> l.contains("ya cerro")));
        assertEquals(xp, clan(1).xp());
    }

    @Test
    void gateClosingWithCreditSwitchesTheFlagOffAndAudits() throws Exception {
        reconcile(1);
        exec("UPDATE clan_nodes SET version='0.1.5' WHERE node='survival2'");     // an old jar came back
        LiveXp.Gate g = live.checkGate().get();
        assertFalse(g.open());
        assertEquals("false", db.read(tx -> daos.settings().all(tx).stream().filter(r -> r.key().equals("xpLiveEnabled")).findFirst().orElseThrow().value()).get());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM clan_audit WHERE action='XP_LIVE_AUTO_OFF'"));
        // without credit the flag is left alone (the gate just holds)
        exec("DELETE FROM clan_audit");
        exec("UPDATE clan_week_clan SET result_json='{}'");
        publish(true);
        live.checkGate().get();
        assertEquals("true", db.read(tx -> daos.settings().all(tx).stream().filter(r -> r.key().equals("xpLiveEnabled")).findFirst().orElseThrow().value()).get());
    }

    @Test
    void autoOffIsNotNeededWhileTheGateIsOpen_estadoReportsTheState() throws Exception {
        reconcile(1);
        List<String> st = live.estado().get();
        assertTrue(st.get(0).contains("ON-abierto"), st.toString());
        assertTrue(st.get(1).contains("1350"), st.toString());
        exec("UPDATE clan_nodes SET version='0.1.5' WHERE node='survival2'");
        st = live.estado().get();
        assertTrue(st.get(0).contains("ON-retenido"), st.toString());
    }

    @Test
    void sweepSeesClansWithoutARowAndRetriesAfterTransientSkips() throws Exception {
        exec("DELETE FROM clan_week_clan WHERE clan_id=1");                       // founded after the last S6
        exec("UPDATE clans SET state='GRACE' WHERE id=2");                        // transient: not ACTIVE
        assertEquals(1, live.sweep(false).get(20, TimeUnit.SECONDS));             // clan 1 (no row) credited, clan 2 skipped
        assertEquals(1350L, clan(1).xp());
        assertEquals(0L, clan(2).xp());
        // blocking condition gone, counters unchanged: the NEXT change-driven sweep must still pick it up
        exec("UPDATE clans SET state='ACTIVE' WHERE id=2");
        assertEquals(1, live.sweep(false).get(20, TimeUnit.SECONDS));
        assertEquals(1350L, clan(2).xp());
        // now settled: an unchanged clan is parked
        assertEquals(0, live.sweep(false).get(20, TimeUnit.SECONDS));
    }

    @Test
    void auditLedgerOfAWeekSurvivesCreditOfTheNextWeek() throws Exception {
        reconcile(1);
        db.tx(tx -> {
            daos.audit().append(tx, new AuditEntry(0L, 0L, "survival", new UUID(0L, 0L), ActorKind.SYSTEM, 1L, "XP_LIVE",
                    "{\"week\":" + cal.next(W) + ",\"delta\":150,\"t\":150}"));
            return null;
        }).get();
        assertEquals(1350L, db.read(tx -> com.cobblegames.clans.xp.LiveXpLedger.auditMax(daos, tx, 1, W)).get());
        assertEquals(150L, db.read(tx -> com.cobblegames.clans.xp.LiveXpLedger.auditMax(daos, tx, 1, cal.next(W))).get());
        assertEquals(0L, db.read(tx -> com.cobblegames.clans.xp.LiveXpLedger.auditMax(daos, tx, 1, cal.previous(W))).get());
        // the JSON ledger is clobbered AFTER next week's credit started: verificar / the close still see the audit copy
        exec("UPDATE clan_week_clan SET result_json='{}' WHERE clan_id=1");
        List<String> st = live.estado().get();
        assertTrue(st.get(1).contains("AVISO"), st.toString());
    }

    @Test
    void revertAndCorrectRefuseWhileAWeekIsSealed() throws Exception {
        reconcile(1);
        publish(false);
        exec("UPDATE clan_weeks SET status='SEALED' WHERE week_id=" + W);
        long xp = clan(1).xp();
        List<String> r = live.revertir(W, 1, true).get();
        assertTrue(r.get(0).startsWith("Rechazado"), r.toString());
        assertEquals(xp, clan(1).xp());
        assertFalse(ledger(1).revoked());
        assertTrue(live.corregir(W, true).get().stream().anyMatch(l -> l.startsWith("Rechazado")));
        exec("UPDATE clan_weeks SET status='OPEN' WHERE week_id=" + W);
        live.revertir(W, 1, true).get();
        assertTrue(ledger(1).revoked());
    }

    @Test
    void displayNodePublishesTheWeekCreditAndDropsItOnANewWeek() throws Exception {
        reconcile(1);
        LiveXpState.reset();
        DefaultLiveXpService display = new DefaultLiveXpService(db, daos, settings, cal, "lobby", false, false, () -> false);
        display.checkGate().get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 6; i++) exec.submit(() -> 0).get();
        assertTrue(LiveXpState.effective());
        assertEquals(1350L, LiveXpState.liveWeek(1));
        assertEquals(0L, LiveXpState.liveWeek(2));
        // Monday: the label "esta semana" must not show last week's total
        setNow(cal.startOf(cal.next(W)) + 600);
        display.checkGate().get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 6; i++) exec.submit(() -> 0).get();
        assertEquals(0L, LiveXpState.liveWeek(1));
    }

    @Test
    void settingsDriveTheBatchSizeAndPause() throws Exception {
        Map<String, String> m = new HashMap<>();
        m.put("xpLiveEnabled", "true");
        m.put("xpLiveBatchSize", "1");
        m.put("xpLiveBatchPauseMs", "0");
        settings.publish(new ClanSettings(m));
        assertEquals(2, live.sweep(true).get(20, TimeUnit.SECONDS));
        assertEquals(1350L, clan(1).xp());
        assertEquals(1350L, clan(2).xp());
    }
}
