package com.cobblegames.clans.prize;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.PrizeRow;
import com.cobblegames.clans.model.PrizeState;
import com.cobblegames.clans.peer.CourierPort;
import com.cobblegames.clans.peer.CourierResult;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.PrizeDao;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.week.WeekCalendar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** The Courier state machine with in-memory fakes: ordering of the step markers, at-most-once, DEFERRED, UNCERTAIN, throttle. */
class PrizeWorkerTest {
    @TempDir Path dir;

    private final DbClock clock = new DbClock();
    private final List<String> events = new ArrayList<>();
    private FakePrizes prizes;
    private DefaultPrizeWorker worker;
    private ConfigManager config;
    private final UUID player = UUID.randomUUID();
    private CourierResult courierAnswer = new CourierResult(CourierResult.Status.SENT, "Sent preset clans_rank_1 to 1 players");
    private boolean courierThrows;
    private boolean lpGrants = true;
    private int sends;

    /** One-row in-memory table. */
    private final class FakePrizes implements PrizeDao {
        final Map<Long, PrizeRow> rows = new java.util.TreeMap<>();

        PrizeRow get(long id) { return rows.get(id); }

        @Override public boolean enqueue(Tx tx, PrizeRow row) { rows.put(row.id(), row); return true; }

        @Override
        public Optional<PrizeRow> claimOne(Tx tx, String node, long leaseUntil, long now) {
            for (PrizeRow r : rows.values()) {
                if (r.state() == PrizeState.PENDING || (r.state() == PrizeState.DEFERRED && r.leaseUntil() <= now)) {
                    PrizeRow c = new PrizeRow(r.id(), r.clanId(), r.weekId(), r.uuid(), r.kind(), r.payloadJson(), PrizeState.SENDING, 1, node, leaseUntil);
                    rows.put(r.id(), c);
                    events.add("claim");
                    return Optional.of(c);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean setStep(Tx tx, long id, int step, long leaseUntil) {
            PrizeRow r = rows.get(id);
            rows.put(id, new PrizeRow(r.id(), r.clanId(), r.weekId(), r.uuid(), r.kind(), r.payloadJson(), r.state(), step, r.node(), leaseUntil));
            events.add("step" + step);
            return true;
        }

        @Override
        public boolean finish(Tx tx, long id, PrizeState state) {
            PrizeRow r = rows.get(id);
            rows.put(id, new PrizeRow(r.id(), r.clanId(), r.weekId(), r.uuid(), r.kind(), r.payloadJson(), state, r.step(), r.node(), r.leaseUntil()));
            events.add("finish:" + state);
            return true;
        }

        @Override public int recoverExpired(Tx tx, long now) { return 0; }
        @Override public List<PrizeRow> forPlayer(Tx tx, UUID uuid, int limit) { return List.of(); }
        @Override public List<PrizeRow> byState(Tx tx, PrizeState state, int limit) { return List.of(); }
        @Override public int queuePosition(Tx tx, long id) { return 0; }
        @Override public Optional<PrizeRow> byId(Tx tx, long id) { return Optional.ofNullable(rows.get(id)); }
    }

    /** Runs every transaction immediately on the caller. */
    private final class SyncDb implements Database {
        private final Tx tx = new Tx() {
            @Override public java.sql.Connection conn() { return null; }
            @Override public long now() { return clock.nowSeconds(); }
            @Override public String node() { return "survival"; }
        };

        @Override
        public <T> CompletableFuture<T> tx(TxBody<T> body) {
            try {
                return CompletableFuture.completedFuture(body.run(tx));
            } catch (SQLException e) {
                return CompletableFuture.failedFuture(e);
            }
        }

        @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return tx(body); }
        @Override public DbExecutor executor() { return null; }
        @Override public DbClock clock() { return clock; }
        @Override public String nodeId() { return "survival"; }
    }

    @BeforeEach
    void setUp() throws Exception {
        ClansConfig cfg = new ClansConfig();
        cfg.nodeId = "survival";
        cfg.courier.enabled = true;
        cfg.courier.perMinute = 5;
        Files.writeString(dir.resolve("config.json"), ConfigManager.GSON.toJson(cfg));
        config = new ConfigManager(dir);
        config.loadInitial();
        prizes = new FakePrizes();
        LuckPermsPort lp = new LuckPermsPort() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<Optional<String>> paidRankGroup(UUID u, Map<String, String> m) { return CompletableFuture.completedFuture(Optional.empty()); }
            @Override public CompletableFuture<Boolean> grantNode(UUID u, String n) { events.add("grant:" + n); return CompletableFuture.completedFuture(lpGrants); }
            @Override public CompletableFuture<Boolean> revokeNode(UUID u, String n) { events.add("revoke"); return CompletableFuture.completedFuture(true); }
            @Override public CompletableFuture<Integer> sweepNodes(String p) { events.add("sweep"); return CompletableFuture.completedFuture(0); }
            @Override public CompletableFuture<Boolean> visible(UUID u, String n) { return CompletableFuture.completedFuture(true); }
        };
        CourierPort courier = new CourierPort() {
            @Override public boolean available() { return true; }
            @Override
            public CompletableFuture<CourierResult> sendPreset(String preset, String node) {
                sends++;
                events.add("send:" + preset + ":" + node);
                if (courierThrows) return CompletableFuture.failedFuture(new IllegalStateException("boom"));
                return CompletableFuture.completedFuture(courierAnswer);
            }
        };
        worker = new DefaultPrizeWorker(new SyncDb(), new Daos(null, null, null, null, null, null, null, prizes, null, null, null, null, null),
                new SettingsHolder(), config, lp, courier, null, new WeekCalendar(ZoneId.of("America/Santiago")));
        int week = new WeekCalendar(ZoneId.of("America/Santiago")).weekIdOf(clock.nowSeconds());
        prizes.enqueue(null, new PrizeRow(7L, 1L, week, player, "RANK_1", "{\"preset\":\"clans_rank_1\"}", PrizeState.PENDING, 0, "", 0L));
    }

    @Test
    void happyPathWritesStepMarkersBeforeTheCommandAndEndsSent() {
        worker.tick();
        assertEquals(PrizeState.SENT, prizes.get(7L).state());
        assertEquals(1, sends);
        int step2 = events.indexOf("step2");
        int step3 = events.indexOf("step3");
        int send = events.indexOf("send:clans_rank_1:riskers.clans.courier." + player);
        assertTrue(events.indexOf("claim") < step2 && step2 < step3 && step3 < send, "markers must be committed before the send: " + events);
        assertTrue(events.indexOf("grant:riskers.clans.courier." + player) < step2);
        assertTrue(events.indexOf("revoke") > send);
    }

    @Test
    void limitDefersWithADueTimeInTheFutureAndRetriesLater() {
        courierAnswer = new CourierResult(CourierResult.Status.LIMIT, "Minute limit reached");
        worker.tick();
        PrizeRow r = prizes.get(7L);
        assertEquals(PrizeState.DEFERRED, r.state());
        assertEquals(0, r.step());
        assertTrue(r.leaseUntil() > clock.nowSeconds());
        assertEquals(1, sends);
        // not due yet: a second tick must not claim it
        worker.tick();
        assertEquals(1, sends);
        // due: claimed again
        prizes.rows.put(7L, new PrizeRow(7L, r.clanId(), r.weekId(), r.uuid(), r.kind(), r.payloadJson(), PrizeState.DEFERRED, 0, "", clock.nowSeconds() - 1));
        courierAnswer = new CourierResult(CourierResult.Status.SENT, "Sent preset clans_rank_1 to 1 players");
        worker.tick();
        assertEquals(2, sends);
        assertEquals(PrizeState.SENT, prizes.get(7L).state());
    }

    @Test
    void unknownOutputIsUncertainAndNeverResentAutomatically() {
        courierAnswer = new CourierResult(CourierResult.Status.UNKNOWN, "");
        worker.tick();
        assertEquals(PrizeState.UNCERTAIN, prizes.get(7L).state());
        worker.tick();
        worker.tick();
        assertEquals(1, sends);
    }

    @Test
    void aCourierFutureThatFailsIsTreatedAsUncertainNotRetried() {
        courierThrows = true;
        worker.tick();
        assertEquals(PrizeState.UNCERTAIN, prizes.get(7L).state());
        assertEquals(1, sends);
    }

    @Test
    void offlinePlayerIsDeferredNotFailed() {
        courierAnswer = new CourierResult(CourierResult.Status.FAILED, "Sent preset clans_rank_1 to 0 players");
        worker.tick();
        assertEquals(PrizeState.DEFERRED, prizes.get(7L).state());
        assertTrue(prizes.get(7L).leaseUntil() > clock.nowSeconds());
    }

    @Test
    void definiteFailureIsFailed() {
        courierAnswer = new CourierResult(CourierResult.Status.FAILED, "Unknown preset clans_rank_1");
        worker.tick();
        assertEquals(PrizeState.FAILED, prizes.get(7L).state());
    }

    @Test
    void luckPermsRefusalNeverReachesTheCommand() {
        lpGrants = false;
        worker.tick();
        assertEquals(0, sends);
        assertEquals(PrizeState.DEFERRED, prizes.get(7L).state());
        assertFalse(events.contains("step3"));
    }

    @Test
    void rowWithoutPresetFails() {
        PrizeRow r = prizes.get(7L);
        prizes.rows.put(7L, new PrizeRow(7L, r.clanId(), r.weekId(), r.uuid(), r.kind(), "{}", PrizeState.PENDING, 0, "", 0L));
        worker.tick();
        assertEquals(PrizeState.FAILED, prizes.get(7L).state());
        assertEquals(0, sends);
    }

    @Test
    void oldPrizesExpire() {
        PrizeRow r = prizes.get(7L);
        prizes.rows.put(7L, new PrizeRow(7L, r.clanId(), 20240101, r.uuid(), r.kind(), r.payloadJson(), PrizeState.PENDING, 0, "", 0L));
        worker.tick();
        assertEquals(PrizeState.FAILED, prizes.get(7L).state());
        assertEquals(0, sends);
    }

    @Test
    void throttleStopsAtPerMinute() throws Exception {
        ClansConfig cfg = new ClansConfig();
        cfg.nodeId = "survival";
        cfg.courier.enabled = true;
        cfg.courier.perMinute = 1;
        Files.writeString(dir.resolve("config.json"), ConfigManager.GSON.toJson(cfg));
        ConfigManager one = new ConfigManager(dir);
        one.loadInitial();
        DefaultPrizeWorker w = new DefaultPrizeWorker(new SyncDb(), new Daos(null, null, null, null, null, null, null, prizes, null, null, null, null, null),
                new SettingsHolder(), one, new LuckPermsPort() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<Optional<String>> paidRankGroup(UUID u, Map<String, String> m) { return CompletableFuture.completedFuture(Optional.empty()); }
            @Override public CompletableFuture<Boolean> grantNode(UUID u, String n) { return CompletableFuture.completedFuture(true); }
            @Override public CompletableFuture<Boolean> revokeNode(UUID u, String n) { return CompletableFuture.completedFuture(true); }
            @Override public CompletableFuture<Integer> sweepNodes(String p) { return CompletableFuture.completedFuture(0); }
            @Override public CompletableFuture<Boolean> visible(UUID u, String n) { return CompletableFuture.completedFuture(true); }
        }, new CourierPort() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<CourierResult> sendPreset(String p, String n) { sends++; return CompletableFuture.completedFuture(courierAnswer); }
        }, null, new WeekCalendar(ZoneId.of("America/Santiago")));
        int week = new WeekCalendar(ZoneId.of("America/Santiago")).weekIdOf(clock.nowSeconds());
        prizes.enqueue(null, new PrizeRow(8L, 1L, week, UUID.randomUUID(), "RANK_2", "{\"preset\":\"clans_rank_2\"}", PrizeState.PENDING, 0, "", 0L));
        w.tick();
        w.tick();
        w.tick();
        assertEquals(1, sends, "only one send per rolling minute with perMinute=1");
    }

    @Test
    void presetAndLimitHelpers() {
        assertEquals("abc", DefaultPrizeWorker.presetOf(new PrizeRow(1, 1, 1, player, "k", "{\"preset\":\" abc \"}", PrizeState.PENDING, 0, "", 0)));
        assertEquals("", DefaultPrizeWorker.presetOf(new PrizeRow(1, 1, 1, player, "k", "not json", PrizeState.PENDING, 0, "", 0)));
        assertEquals(90L, DefaultPrizeWorker.limitDelaySeconds("Minute limit reached"));
        assertEquals(1200L, DefaultPrizeWorker.limitDelaySeconds("hourly limit"));
        assertEquals(3600L, DefaultPrizeWorker.limitDelaySeconds("daily limit"));
    }

    @Test
    void courierOutputParsing() {
        assertEquals(CourierResult.Status.SENT, ConsoleCourierPort.parse(List.of("Sent preset gift to 1 players")).status());
        assertEquals(CourierResult.Status.FAILED, ConsoleCourierPort.parse(List.of("Sent preset gift to 0 players")).status());
        assertEquals(CourierResult.Status.LIMIT, ConsoleCourierPort.parse(List.of("You have reached the daily limit")).status());
        assertEquals(CourierResult.Status.FAILED, ConsoleCourierPort.parse(List.of("Unknown or incomplete command")).status());
        assertEquals(CourierResult.Status.UNKNOWN, ConsoleCourierPort.parse(List.of()).status());
        assertEquals(CourierResult.Status.UNKNOWN, ConsoleCourierPort.parse(List.of("something else entirely")).status());
        // "generate" must not look like a rate limit
        assertEquals(CourierResult.Status.UNKNOWN, ConsoleCourierPort.parse(List.of("generated the thing")).status());
        // 10 players is not "1 player"
        assertNotEquals(CourierResult.Status.SENT, ConsoleCourierPort.parse(List.of("Sent preset gift to 10 players")).status());
    }

    @Test
    void commandTemplateAcceptsOnlyPlainTokens() {
        assertEquals("mailadmin preset send gift permission riskers.clans.courier.abc-1",
                ConsoleCourierPort.buildCommand("/mailadmin preset send {preset} permission {node}", "gift", "riskers.clans.courier.abc-1"));
        assertNull(ConsoleCourierPort.buildCommand("mailadmin {preset} {node}", "gift; stop", "n"));
        assertNull(ConsoleCourierPort.buildCommand("mailadmin {preset} {node}", "gift", "n n"));
        assertNull(ConsoleCourierPort.buildCommand("mailadmin {preset} {node}", "", "n"));
        assertEquals("mailadmin", ConsoleCourierPort.firstToken("/mailadmin preset send"));
    }
}
