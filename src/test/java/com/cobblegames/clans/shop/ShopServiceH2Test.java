package com.cobblegames.clans.shop;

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
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** DefaultShopService on the real V001 schema: charge, ledger row, audit, officer cap, refund. Clan 10 starts with bank 1000 dep + 500 prize. */
class ShopServiceH2Test {
    private static Connection conn;
    private static String schemaProblem;
    private static final long NOW = 1_700_000_000L;

    private final Daos daos = JdbcDaos.create();
    private final List<String> audits = new ArrayList<>();
    private final List<Long> refreshed = new ArrayList<>();
    private final Map<String, String> live = new HashMap<>();
    private boolean writable = true;
    private ShopService svc;

    private static UUID u(int n) { return new UUID(0L, n); }
    private static Actor actor(int n) { return new Actor(u(n), "P" + n, true, false); }

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_shop;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (InputStream in = ShopServiceH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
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

    private H2Database db;

    @BeforeEach
    void clean(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the schema: " + schemaProblem);
        for (String t : new String[] {"clan_members", "clans", "clan_audit", "clan_ledger", "clan_events"}) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        conn.setAutoCommit(true);
        audits.clear();
        refreshed.clear();
        live.clear();
        live.put("shopEnabled", "true");
        writable = true;
        db = new H2Database();
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) { return CompletableFuture.completedFuture(null); }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) throws SQLException {
                audits.add(action);
                daos.audit().append(tx, new AuditEntry(0L, tx.now(), tx.node(), a, k, c, action, d));
            }
        };
        Files.writeString(dir.resolve("tienda_bloques_t.json"), "{\"items\":{"
                + "\"stone\":{\"item\":\"minecraft:stone\",\"name\":\"<white>Piedra\",\"click_actions\":{"
                + "\"g\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"left_click\",\"commands\":[\"give %player% minecraft:stone 1\"]},"
                + "\"c\":{\"type\":\"CURRENCY_WITHDRAW\",\"click\":\"left_click\",\"amount\":10}}}}}", StandardCharsets.UTF_8);
        ShopCatalog cat = new ShopCatalog();
        assertTrue(cat.reload(dir, "tienda_bloques_"));
        svc = new DefaultShopService(db, daos, () -> new ClanSettings(live), cat, audit, () -> ZoneId.of("America/Santiago"),
                () -> writable, refreshed::add);
        db.tx(tx -> {
            daos.clans().insertWithId(tx, TestRows.clan(10, "Alfa", 1, ClanState.ACTIVE, 1, u(1)));
            daos.clans().insertWithId(tx, TestRows.clan(11, "Beta", 1, ClanState.FROZEN, 1, u(5)));
            daos.members().insert(tx, TestRows.member(u(1), 10, ClanRole.LEADER, 1, "P1"));
            daos.members().insert(tx, TestRows.member(u(2), 10, ClanRole.OFFICER, 1, "P2"));
            daos.members().insert(tx, TestRows.member(u(3), 10, ClanRole.MEMBER, 1, "P3"));
            daos.members().insert(tx, TestRows.member(u(5), 11, ClanRole.LEADER, 1, "P5"));
            return null;
        }).get();
    }

    private ClanRow clan(long id) throws Exception { return db.read(tx -> daos.clans().byId(tx, id).orElseThrow()).get(); }

    private static long count(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }

    private static ErrorCode code(Result<?> r) { return ((Result.Err<?>) r).code(); }
    private static String detail(Result<?> r) { return ((Result.Err<?>) r).detail(); }

    @Test
    void leaderBuysTheBankPaysAndTheLedgerNamesTheBuyer() throws Exception {
        Result<ShopService.Receipt> r = svc.buy(actor(1), "minecraft:stone", 64).get();
        assertTrue(r.isOk(), String.valueOf(r));
        ShopService.Receipt rc = ((Result.Ok<ShopService.Receipt>) r).value();
        assertEquals(640, rc.cost());
        assertEquals(640, rc.fromDep() + rc.fromPrize());
        assertTrue(rc.fromDep() >= 320, "at least half comes from deposits (minDepositSharePct)");
        assertEquals("Piedra", rc.name());
        ClanRow c = clan(10);
        assertEquals(1500 - 640, c.bankDep() + c.bankPrize());
        assertEquals(rc.bankAfter(), c.bankDep() + c.bankPrize());
        assertEquals(1, count("SELECT COUNT(*) FROM clan_ledger WHERE kind='TAGBUY' AND state='APPLIED' AND amount=640 AND idem_key LIKE 'SHOP:%' AND uuid='" + u(1) + "'"));
        assertEquals(List.of("shop.buy"), audits);
        assertEquals(List.of(10L), refreshed);
        assertTrue(count("SELECT COUNT(*) FROM clan_events WHERE clan_id=10") >= 1, "other nodes are told (BANK event)");
    }

    @Test
    void officerBuysButAPlainMemberAndAnOutsiderDoNot() throws Exception {
        assertTrue(svc.buy(actor(2), "stone", 10).get().isOk());
        Result<ShopService.Receipt> member = svc.buy(actor(3), "stone", 10).get();
        assertEquals(ErrorCode.NO_PERMISSION, code(member));
        assertEquals("shop_role", detail(member));
        assertEquals(ErrorCode.NOT_IN_CLAN, code(svc.buy(actor(9), "stone", 10).get()));
        live.put("shopRole", "1");
        assertEquals(ErrorCode.NO_PERMISSION, code(svc.buy(actor(2), "stone", 10).get()), "shopRole 1 = leader only");
        assertEquals(1500 - 100, clan(10).bankDep() + clan(10).bankPrize(), "refused purchases never touch the bank");
    }

    @Test
    void refusalsLeaveTheBankAlone() throws Exception {
        assertEquals(ErrorCode.NOT_FOUND, code(svc.buy(actor(1), "minecraft:diamond_block", 1).get()));
        assertEquals(ErrorCode.LIMIT_REACHED, code(svc.buy(actor(1), "stone", 0).get()));
        assertEquals(ErrorCode.LIMIT_REACHED, code(svc.buy(actor(1), "stone", 2305).get()));
        Result<ShopService.Receipt> poor = svc.buy(actor(1), "stone", 200).get();   // 2000 > 1500
        assertEquals(ErrorCode.INSUFFICIENT_FUNDS, code(poor));
        assertEquals(ErrorCode.STATE_FORBIDS, code(svc.buy(actor(5), "stone", 1).get()), "a frozen clan cannot spend");
        live.put("shopEnabled", "false");
        assertEquals("shop_off", detail(svc.buy(actor(1), "stone", 1).get()));
        live.put("shopEnabled", "true");
        live.put(com.cobblegames.clans.model.SettingKeys.FROZEN_ALL, "true");
        assertEquals(ErrorCode.MAINTENANCE, code(svc.buy(actor(1), "stone", 1).get()));
        live.remove(com.cobblegames.clans.model.SettingKeys.FROZEN_ALL);
        writable = false;
        assertEquals(ErrorCode.NODE_READ_ONLY, code(svc.buy(actor(1), "stone", 1).get()));
        assertEquals(1500, clan(10).bankDep() + clan(10).bankPrize());
        assertEquals(0, count("SELECT COUNT(*) FROM clan_ledger"));
        assertTrue(audits.isEmpty());
    }

    @Test
    void depositShareRuleStillApplies() throws Exception {
        // 1500 in the bank but only 1000 are deposits: with 50 % the most a purchase can cost is 1500 (750 dep + 500 prize needs dep 1000 for the rest)
        assertTrue(svc.buy(actor(1), "stone", 150).get().isOk());   // 1500: 1000 dep + 500 prize
        assertEquals(0, clan(10).bankDep() + clan(10).bankPrize());
        assertEquals(ErrorCode.INSUFFICIENT_FUNDS, code(svc.buy(actor(1), "stone", 1).get()));
    }

    @Test
    void officerDailyCapCountsOnlyThatOfficerAndNeverTheLeader() throws Exception {
        live.put("shopOfficerDailyMax", "300");
        assertTrue(svc.buy(actor(2), "stone", 20).get().isOk());   // 200
        Result<ShopService.Receipt> over = svc.buy(actor(2), "stone", 20).get();   // 200 more > 300
        assertEquals(ErrorCode.LIMIT_REACHED, code(over));
        assertEquals("shop_daily:100", detail(over));
        assertTrue(svc.buy(actor(2), "stone", 10).get().isOk(), "exactly up to the cap");
        assertTrue(svc.buy(actor(1), "stone", 50).get().isOk(), "the leader has no cap");
        live.put("shopOfficerDailyMax", "0");
        assertTrue(svc.buy(actor(2), "stone", 10).get().isOk(), "0 = no cap");
    }

    @Test
    void refundPutsBothBalancesBackExactlyOnce() throws Exception {
        ClanRow before = clan(10);
        ShopService.Receipt rc = ((Result.Ok<ShopService.Receipt>) svc.buy(actor(1), "stone", 100).get()).value();
        assertTrue(svc.refund(rc, "undelivered").get().isOk());
        ClanRow after = clan(10);
        assertEquals(before.bankDep(), after.bankDep());
        assertEquals(before.bankPrize(), after.bankPrize());
        Result<Long> twice = svc.refund(rc, "undelivered").get();
        assertEquals(ErrorCode.CONFLICT, code(twice));
        assertEquals(before.bankDep(), clan(10).bankDep(), "a second refund of the same receipt changes nothing");
        assertEquals(List.of("shop.buy", "shop.refund"), audits);
        assertEquals(1, count("SELECT COUNT(*) FROM clan_ledger WHERE kind='REFUND' AND state='APPLIED' AND amount=1000"));
    }

    @Test
    void clanWeeklyCapCountsEveryBuyerLeaderIncluded() throws Exception {
        live.put("shopClanWeeklyMax", "500");
        live.put("shopOfficerDailyMax", "0");
        assertTrue(svc.buy(actor(2), "stone", 30).get().isOk());   // officer 300
        Result<ShopService.Receipt> over = svc.buy(actor(1), "stone", 30).get();   // leader 300 more > 500
        assertEquals(ErrorCode.LIMIT_REACHED, code(over));
        assertEquals("shop_weekly:200", detail(over));
        assertTrue(svc.buy(actor(1), "stone", 20).get().isOk(), "exactly up to the cap");
        assertEquals(ErrorCode.LIMIT_REACHED, code(svc.buy(actor(2), "stone", 1).get()));
        live.put("shopClanWeeklyMax", "0");
        assertTrue(svc.buy(actor(1), "stone", 1).get().isOk(), "0 = no cap");
        assertEquals(1_699_844_400L, ShopRules.weekStart(NOW, ZoneId.of("America/Santiago")), "Monday 2023-11-13 00:00 Chile (UTC-3)");
    }

    @Test
    void quoteMatchesTheCharge() throws Exception {
        live.put("shopPricePct", "150");
        assertEquals(960L, ((Result.Ok<Long>) svc.quote("stone", 64)).value());
        ShopService.Receipt rc = ((Result.Ok<ShopService.Receipt>) svc.buy(actor(1), "stone", 64).get()).value();
        assertEquals(960, rc.cost());
    }
}
