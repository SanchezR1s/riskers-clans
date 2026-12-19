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
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.prize.DefaultPrizeService;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.tax.TaxEngine;
import com.cobblegames.clans.tax.TaxOutcome;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The whole Monday close (S1..S7) against H2 in MariaDB mode with the real V001 schema and the real Jdbc DAOs: ranking, bank prizes, XP, crown,
 * item prizes, next-week generation, rivals, notices, re-run idempotency and the rolled-back simulation. Skipped (assumption) if H2 cannot create the schema.
 */
class WeeklyCloseH2Test {
    private static final int W = 20261019;
    private static final int NEXT = 20261026;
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
    private DefaultWeeklyService service;
    private final AtomicInteger taxCalls = new AtomicInteger();
    private final List<Integer> taxWeeks = new ArrayList<>();

    @BeforeAll
    static void schema() {
        try {
            ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:week_close;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (Connection c = ds.getConnection(); InputStream in = WeeklyCloseH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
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

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        try (Connection c = ds.getConnection()) {
            for (String t : TABLES) try (Statement st = c.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        long now = cal.closeAt(W) + 300;                                       // Monday 00:15, right after the grace
        clock.setOffsetForTest(now * 1000L - System.currentTimeMillis());
        exec = new DbExecutor();
        db = new JdbcDatabase(ds, exec, clock, "survival");
        ServiceRegistry services = new ServiceRegistry();
        SettingsHolder settings = new SettingsHolder();
        services.put(PrizeService.class, new DefaultPrizeService(db, daos, settings, null));
        services.put(TaxEngine.class, new TaxEngine() {
            @Override
            public TaxOutcome closeWeek(com.cobblegames.clans.db.Tx tx, long clanId, int weekT, long ownerEpoch, boolean dryRun) throws java.sql.SQLException {
                if (!daos.jobs().holdsEpoch(tx, cal.previous(weekT), AbstractStep.jobStep(CloseStep.S4_TAX), ownerEpoch)) throw new IllegalStateException("fenced");
                taxCalls.incrementAndGet();
                taxWeeks.add(weekT);
                return TaxOutcome.PAID;
            }
            @Override public CompletableFuture<Result<Ack>> payCurrentWeek(Actor a) { return CompletableFuture.completedFuture(Result.ok(Ack.OK)); }
            @Override public CompletableFuture<Result<Ack>> pauseTax(Actor a) { return CompletableFuture.completedFuture(Result.ok(Ack.OK)); }
            @Override public long projected(ClanRow clan, int currentMembers, ClanSettings s) { return 0; }
        });
        DefaultMissionGenerator gen = new DefaultMissionGenerator();
        JsonMissionPool pool = JsonMissionPool.of(JsonMissionPool.defaults());
        List<CloseStepHandler> steps = List.of(new S1SealStep(daos, cal), new S2SettleStep(daos, cal), new S3PrizesStep(daos),
                new S4TaxStep(daos, cal), new S5TransitionsStep(daos), new S6GenerateStep(daos, cal, gen, pool), new S7NotifyStep(daos, cal));
        service = new DefaultWeeklyService(db, daos, settings, cal, services, steps, gen, pool);
        seed();
    }

    @AfterEach
    void tearDown() {
        if (service != null) service.stop();
        if (exec != null) exec.close();
    }

    /** 4 level-1 clans of 3 members. Qualified members: clan1 3, clan2 2, clan3 1, clan4 0. Missions: 3 of 4 required done everywhere. */
    private void seed() throws Exception {
        int[] qualified = {3, 2, 1, 0};
        db.tx(tx -> {
            long start = cal.startOf(W);
            daos.weeks().upsertWeek(tx, new com.cobblegames.clans.model.WeekRow(W, "[]", "OPEN", start, 0L, 0L));
            for (int clan = 1; clan <= 4; clan++) {
                daos.clans().insertWithId(tx, TestRows.clan(clan, "Clan" + clan, 1, ClanState.ACTIVE, 1, u(clan, 0)));
                for (int m = 0; m < 3; m++) {
                    UUID id = u(clan, m);
                    daos.members().insert(tx, TestRows.member(id, clan, m == 0 ? ClanRole.LEADER : ClanRole.MEMBER, 1000L, "P" + clan + m));
                    daos.players().touch(tx, id, "P" + clan + m, true, 40_000L);          // 11 h played
                    boolean q = m < qualified[clan - 1];
                    long pts = q ? (clan == 1 ? 300 : clan == 2 ? 250 : 220) : 10;
                    String byType = q ? "{\"CAPTURADORES\":" + (pts - 60) + ",\"ENTRENADORES\":60}" : "{\"CAPTURADORES\":10}";
                    daos.weeks().upsertMemberWeek(tx, TestRows.weekMember(clan, W, id, pts, byType));
                }
                daos.weeks().insertMissions(tx, List.of(
                        new MissionRow(clan, W, 0, MissionType.GRAN_META, 100, 100, 0),
                        new MissionRow(clan, W, 1, MissionType.CAPTURADORES, 50, 50, 2),
                        new MissionRow(clan, W, 2, MissionType.ENTRENADORES, 50, 50, 3),
                        new MissionRow(clan, W, 3, MissionType.CRIADORES, 50, 10, 6)));
            }
            return null;
        }).get();
        // the previous week's tax snapshot is not needed here (the tax engine is a stub)
    }

    private long scalar(String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private ClanRow clan(long id) throws Exception { return db.read(tx -> daos.clans().byId(tx, id).orElseThrow()).get(); }

    @Test
    void fullCloseRanksPaysAndOpensTheNextWeek() throws Exception {
        assertTrue(service.closeWeek(W));

        assertEquals("CLOSED", db.read(tx -> daos.weeks().week(tx, W).orElseThrow().status()).get());
        assertEquals(7L, scalar("SELECT COUNT(*) FROM clan_jobs WHERE week_id=" + W + " AND state='DONE'"));

        // ranking
        for (int clan = 1; clan <= 4; clan++) {
            int expected = clan;
            assertEquals(expected, db.read(tx -> daos.weeks().clanWeek(tx, W, expected).orElseThrow().rankPos()).get(), "rank of clan " + clan);
        }

        // bank prizes: 3 missions x 15000 + 3000 per qualified member + the rank prize x min(1, qualified / ceil(N/2))
        assertEquals(500 + 45_000 + 9_000 + 100_000, clan(1).bankPrize());
        assertEquals(500 + 45_000 + 6_000 + 60_000, clan(2).bankPrize());
        assertEquals(500 + 45_000 + 3_000 + 17_500, clan(3).bankPrize());      // 1 qualified of ceil(3/2)=2: half of 35000
        assertEquals(500 + 45_000, clan(4).bankPrize());                       // nobody qualified: no ranking prize, no goal bonus
        assertEquals(1000L, clan(1).bankDep());                                // prizes never touch the deposit balance
        assertEquals(5L + 5L + 5L + 3L, scalar("SELECT COUNT(*) FROM clan_ledger WHERE kind='PRIZE'"));

        // xp, markers, crown
        assertEquals(W, clan(1).xpAppliedWeek());
        assertTrue(clan(1).xp() > clan(4).xp());
        assertEquals("CROWN_GOLD", clan(1).weeklyEffect());
        assertEquals("CROWN_SILVER", clan(2).weeklyEffect());
        assertEquals("CROWN_BRONZE", clan(3).weeklyEffect());
        assertEquals("", clan(4).weeklyEffect());
        assertEquals(1, clan(1).streak());                                      // 3 of 4 required missions = 75 %

        // item prizes: one per qualified member of the placed clans, all PENDING for the worker
        assertEquals(3L + 2L + 1L, scalar("SELECT COUNT(*) FROM clan_prizes"));
        assertEquals(6L, scalar("SELECT COUNT(*) FROM clan_prizes WHERE state='PENDING' AND step=0"));
        assertEquals(3L, scalar("SELECT COUNT(*) FROM clan_prizes WHERE clan_id=1 AND kind='RANK_1'"));

        // tax of week T = W+1, once per live clan, fenced on the closing week
        assertEquals(4, taxCalls.get());
        assertTrue(taxWeeks.stream().allMatch(w -> w == NEXT));

        // next week: row, missions for every clan, rivals paired by neighbouring score
        assertEquals("OPEN", db.read(tx -> daos.weeks().week(tx, NEXT).orElseThrow().status()).get());
        for (long clan = 1; clan <= 4; clan++) {
            long c = clan;
            assertTrue(db.read(tx -> daos.weeks().missions(tx, c, NEXT)).get().size() >= 4, "missions of clan " + clan);
            assertEquals(3, db.read(tx -> daos.weeks().clanWeek(tx, NEXT, c).orElseThrow().memberSnapshotN()).get());
        }
        assertEquals(2L, db.read(tx -> daos.weeks().clanWeek(tx, NEXT, 1).orElseThrow().rivalId()).get());
        assertEquals(1L, db.read(tx -> daos.weeks().clanWeek(tx, NEXT, 2).orElseThrow().rivalId()).get());
        assertEquals(4L, db.read(tx -> daos.weeks().clanWeek(tx, NEXT, 3).orElseThrow().rivalId()).get());

        // one summary notice per member
        assertEquals(12L, scalar("SELECT COUNT(*) FROM clan_notices"));
    }

    @Test
    void runningTheWholeCloseTwiceDoesNotPayTwice() throws Exception {
        assertTrue(service.closeWeek(W));
        long bank1 = clan(1).bankPrize();
        long xp1 = clan(1).xp();
        long ledger = scalar("SELECT COUNT(*) FROM clan_ledger");
        long prizes = scalar("SELECT COUNT(*) FROM clan_prizes");
        long notices = scalar("SELECT COUNT(*) FROM clan_notices");
        long missions = scalar("SELECT COUNT(*) FROM clan_week_mission");
        // simulate a crash that lost every job marker and the CLOSED status
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE clan_jobs SET state='PENDING', lease_until=0");
            st.execute("UPDATE clan_weeks SET status='SEALED' WHERE week_id=" + W);
        }
        assertTrue(service.closeWeek(W));
        assertEquals(bank1, clan(1).bankPrize());
        assertEquals(xp1, clan(1).xp());
        assertEquals(ledger, scalar("SELECT COUNT(*) FROM clan_ledger"));
        assertEquals(prizes, scalar("SELECT COUNT(*) FROM clan_prizes"));
        assertEquals(notices, scalar("SELECT COUNT(*) FROM clan_notices"));
        assertEquals(missions, scalar("SELECT COUNT(*) FROM clan_week_mission"));
    }

    @Test
    void aStaleLeaseOwnerCannotMutate() throws Exception {
        // a first owner takes S3, then a second node takes over (epoch moves on): the first owner's step must abort and write nothing
        long first = db.tx(tx -> daos.jobs().acquire(tx, W, AbstractStep.jobStep(CloseStep.S3_PRIZES), "survival", tx.now(), 120)).get().orElseThrow();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE clan_jobs SET owner_epoch=owner_epoch+1, owner_node='survival2' WHERE week_id=" + W + " AND step=3");
        }
        S3PrizesStep s3 = new S3PrizesStep(daos);
        CloseContext ctx = new CloseContext(db, W, first, false, new SettingsHolder(), new ServiceRegistry());
        assertThrows(LeaseLostException.class, () -> s3.run(ctx));
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_ledger"));
        assertEquals(500L, clan(1).bankPrize());
    }

    @Test
    void simulationRunsEverythingAndRollsBack() throws Exception {
        WeeklyService.WeekStatus st = service.simulate(W).get();
        assertTrue(st.status().startsWith("SIMULACRO OK"), st.status());
        assertTrue(st.status().contains("S3_PRIZES"));
        assertEquals("OPEN", db.read(tx -> daos.weeks().week(tx, W).orElseThrow().status()).get());
        assertEquals(500L, clan(1).bankPrize());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_ledger"));
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_prizes"));
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_notices"));
        assertTrue(db.read(tx -> daos.weeks().week(tx, NEXT)).get().isEmpty());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_jobs WHERE state='DONE'"));
        // and the real close afterwards still works
        assertTrue(service.closeWeek(W));
        assertEquals(500 + 45_000 + 9_000 + 100_000, clan(1).bankPrize());
    }

    @Test
    void frozenClansEarnNothing() throws Exception {
        db.tx(tx -> {
            ClanRow c = daos.clans().byId(tx, 2).orElseThrow();
            ClanRow frozen = new ClanRow(c.id(), c.name(), c.nameKey(), c.tagText(), c.tagKey(), c.tagSpecJson(), c.tagRenderJson(), ClanState.FROZEN,
                    c.unpaidWeeks(), c.lastUnpaidWeek(), c.taxPaidWeek(), c.debt(), c.level(), c.xp(), c.xpAppliedWeek(), c.bankDep(), c.bankPrize(),
                    c.leaderUuid(), c.leaderTier(), c.tierGraceUntil(), c.selectedByRank(), c.recruiting(), c.motto(), c.streak(), c.bestStreak(),
                    c.weeklyEffect(), c.weeklyEffectUntil(), c.tagChangedAt(), c.leaderChangedAt(), c.leaderXferUntil(), c.dissolveRequestedAt(),
                    c.taxHolidayUntil(), c.taxPauseUsedAt(), c.createdAt(), c.frozenAt(), c.disbandedAt(), c.version());
            assertTrue(daos.clans().updateIfVersion(tx, frozen, c.version()));
            return null;
        }).get();
        assertTrue(service.closeWeek(W));
        assertEquals(500L, clan(2).bankPrize());
        assertEquals(0L, scalar("SELECT COUNT(*) FROM clan_prizes WHERE clan_id=2"));
        assertTrue(db.read(tx -> daos.weeks().missions(tx, 2, NEXT)).get().isEmpty());   // frozen clans get no missions
    }
}
