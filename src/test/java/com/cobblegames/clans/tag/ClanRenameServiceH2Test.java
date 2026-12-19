package com.cobblegames.clans.tag;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.peer.PermissionsPort;
import com.cobblegames.clans.peer.Peers;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ClanRenameService over the real Jdbc DAOs, the real V001 schema (H2, MariaDB mode) and the REAL DefaultBankService (its package-private
 * constructor is reached by reflection; PendingOps is unused by chargeInTx, so null is passed for it).
 */
class ClanRenameServiceH2Test {
    private static final long DAY = 86_400L;
    private static final long COST = 50_000L;
    private static Connection conn;
    private static String schemaProblem;
    private static long now = 1_700_000_000L;

    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_ledger", "clan_events", "clan_audit",
            "clan_name_reservations", "clan_settings"};

    private final Daos daos = JdbcDaos.create();
    private H2Database db;
    private ClanRenameService svc;
    private SnapshotHolder snap;
    private final List<Long> refreshed = new ArrayList<>();

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_rename;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            try (InputStream in = ClanRenameServiceH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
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
                    @Override public long now() { return now; }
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

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        for (String t : TABLES) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        now = 1_700_000_000L;
        refreshed.clear();
        snap = new SnapshotHolder();

        Path dir = Files.createTempDirectory("clans-rename-test");
        Files.writeString(dir.resolve("config.json"), "{\"nodeMode\":\"FULL\",\"nodeId\":\"t\"}", StandardCharsets.UTF_8);
        ConfigManager cm = new ConfigManager(dir);
        cm.loadInitial();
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
                daos.audit().append(tx, new AuditEntry(0L, tx.now(), tx.node(), a, k, c, action, d));
            }
        };
        SettingsHolder settings = new SettingsHolder();
        Peers peers = Peers.none(new PermissionsPort() {
            @Override public boolean has(net.minecraft.server.command.ServerCommandSource s, String node, int level) { return false; }
            @Override public boolean has(UUID player, String node) { return false; }
        });
        ModuleContext ctx = new ModuleContext(cm, db, daos, snap, settings, peers, "boot");

        Constructor<?> bc = Class.forName("com.cobblegames.clans.bank.DefaultBankService").getDeclaredConstructors()[0];
        bc.setAccessible(true);
        BankService bank = (BankService) bc.newInstance(db, daos, settings, cm, snap, sync, audit, peers.economy(), null);
        ServiceRegistry services = new ServiceRegistry();
        services.put(BankService.class, bank);
        svc = new ClanRenameService(ctx, services, TagLists.of(TagLists.defaultJson()), sync, audit);
    }

    // ------------------------------------------------------------------ fixtures

    private static UUID u(int n) { return new UUID(0L, n); }

    private static Actor actor(int n) { return new Actor(u(n), "P" + n, true, false); }

    private ClanRow clanRow(long id, String name, long bankDep, UUID leader) {
        return new ClanRow(id, name, TagSanitizer.skeleton(name), "T" + id, "t" + id, "{}", "{}", ClanState.ACTIVE,
                0, 0, 0, 0L,
                1, 0L, 0, bankDep, 0L,
                leader, 0, 0L, "", Recruiting.REQUEST,
                "", 0, 0, "",
                0L, 0L, 0L, 0L, 0L, 0L, 0L,
                now, 0L, 0L, 1L);
    }

    /** Clan {@code id}, leader player 1000*id and plain member 1000*id+1, both published in the snapshot. */
    private void seedClan(long id, String name, long bankDep) throws Exception {
        int leader = (int) id * 1000;
        db.tx(tx -> {
            daos.clans().insertWithId(tx, clanRow(id, name, bankDep, u(leader)));
            daos.members().insert(tx, new MemberRow(u(leader), id, ClanRole.LEADER, now - 100 * DAY, now, "P" + leader, true, 0L));
            daos.members().insert(tx, new MemberRow(u(leader + 1), id, ClanRole.MEMBER, now - 50 * DAY, now, "P" + (leader + 1), true, 0L));
            return null;
        }).get();
        Map<UUID, PlayerClanView> players = new HashMap<>(snap.get().players());
        players.put(u(leader), new PlayerClanView(u(leader), id, ClanRole.LEADER, TagRender.EMPTY, 1L));
        players.put(u(leader + 1), new PlayerClanView(u(leader + 1), id, ClanRole.MEMBER, TagRender.EMPTY, 1L));
        snap.publish(new ClanSnapshot(players, Map.of(), Map.of(), List.of(), 0L, 0L, false));
    }

    private ClanRow clan(long id) throws Exception {
        return db.read(tx -> daos.clans().byId(tx, id)).get().orElseThrow();
    }

    private long count(String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long renameAudits() throws Exception { return count("SELECT COUNT(*) FROM clan_audit WHERE action='clan_rename'"); }

    private static void err(Result<?> r, ErrorCode code) {
        assertTrue(r instanceof Result.Err, () -> "expected " + code + " but got " + r);
        assertEquals(code, ((Result.Err<?>) r).code(), () -> "wrong code: " + r);
    }

    private static String detail(Result<?> r) { return ((Result.Err<?>) r).detail(); }

    // ------------------------------------------------------------------ cases

    @Test
    void unconfirmedAsksForConfirmationAndWritesNothing() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        long v0 = clan(1).version();
        long events0 = count("SELECT COUNT(*) FROM clan_events");   // seeding may already log an event
        Result<ClanRenameService.Quote> r = svc.rename(actor(1000), "Gamma Nuevo", false).get();
        err(r, ErrorCode.NEEDS_CONFIRMATION);
        assertEquals("Gamma Nuevo|" + COST + "|" + (30 * DAY), detail(r));
        ClanRow c = clan(1);
        assertEquals("Alfa", c.name());
        assertEquals(200_000L, c.bankDep());
        assertEquals(v0, c.version());
        assertEquals(0L, renameAudits());
        assertEquals(0L, count("SELECT COUNT(*) FROM clan_ledger"));
        assertEquals(events0, count("SELECT COUNT(*) FROM clan_events"));
        assertTrue(refreshed.isEmpty());
    }

    @Test
    void confirmedRenamesChargesAuditsEventAndRefreshes() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        long v0 = clan(1).version();
        Result<ClanRenameService.Quote> r = svc.rename(actor(1000), "Gamma Nuevo", true).get();
        assertTrue(r instanceof Result.Ok, () -> "expected Ok but got " + r);
        assertEquals(new ClanRenameService.Quote("Gamma Nuevo", COST), ((Result.Ok<ClanRenameService.Quote>) r).value());
        ClanRow c = clan(1);
        assertEquals("Gamma Nuevo", c.name());
        assertEquals(TagSanitizer.skeleton("Gamma Nuevo"), c.nameKey());
        assertEquals(200_000L - COST, c.bankDep());
        assertTrue(c.version() > v0);
        assertEquals(1L, renameAudits());
        assertEquals(1L, count("SELECT COUNT(*) FROM clan_ledger WHERE kind='TAGBUY' AND amount=" + COST + " AND idem_key='REN:1:" + v0 + "'"));
        List<ClanEvent> ev = db.read(tx -> daos.events().since(tx, 0L, 0L)).get();
        assertTrue(ev.stream().anyMatch(e -> e.clanId() == 1L && e.kind() == EventKind.CLAN && e.version() == c.version()), () -> "events: " + ev);
        assertTrue(refreshed.contains(1L), "clan refreshed in sync");
    }

    @Test
    void secondRenameWithinCooldownIsRefusedAndWorksAfterThirtyDays() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        assertTrue(svc.rename(actor(1000), "Gamma Nuevo", true).get() instanceof Result.Ok);
        now += 10 * DAY;
        Result<ClanRenameService.Quote> r = svc.rename(actor(1000), "Delta Nuevo", true).get();
        err(r, ErrorCode.COOLDOWN);
        assertTrue(detail(r).startsWith("rename:"), detail(r));
        assertEquals(20 * DAY, Long.parseLong(detail(r).substring("rename:".length())));
        assertEquals("Gamma Nuevo", clan(1).name());
        assertEquals(1L, renameAudits());
        now += 20 * DAY + 1;
        Result<ClanRenameService.Quote> r2 = svc.rename(actor(1000), "Delta Nuevo", true).get();
        assertTrue(r2 instanceof Result.Ok, () -> "expected Ok but got " + r2);
        assertEquals("Delta Nuevo", clan(1).name());
        assertEquals(200_000L - 2 * COST, clan(1).bankDep());
        assertEquals(2L, renameAudits());
    }

    @Test
    void nameUsedByAnotherClanIsTaken() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        seedClan(2, "Beta Fuerte", 0L);
        err(svc.rename(actor(1000), "Beta Fuerte", false).get(), ErrorCode.NAME_TAKEN);
        err(svc.rename(actor(1000), "beta  fuerte", true).get(), ErrorCode.NAME_TAKEN);   // same skeleton, different case/spacing
        assertEquals("Alfa", clan(1).name());
        assertEquals(200_000L, clan(1).bankDep());
        assertEquals(0L, renameAudits());
    }

    @Test
    void nameLiveReservedByAnotherClanIsTakenButExpiredIsNot() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        String key = TagSanitizer.skeleton("Gamma Nuevo");
        try (Statement st = conn.createStatement()) {
            st.execute("INSERT INTO clan_name_reservations(name_key, tag_key, clan_id, uuid, until_ts) VALUES ('" + key + "','rsv',99,'"
                    + u(5) + "'," + (now + 600) + ")");
        }
        err(svc.rename(actor(1000), "Gamma Nuevo", false).get(), ErrorCode.NAME_TAKEN);
        now += 601;   // reservation expired
        err(svc.rename(actor(1000), "Gamma Nuevo", false).get(), ErrorCode.NEEDS_CONFIRMATION);
    }

    @Test
    void nonLeaderIsRefused() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        Result<ClanRenameService.Quote> r = svc.rename(actor(1001), "Gamma Nuevo", true).get();
        err(r, ErrorCode.NO_PERMISSION);
        assertEquals("rename_leader", detail(r));
        assertEquals("Alfa", clan(1).name());
        assertEquals(200_000L, clan(1).bankDep());
    }

    @Test
    void notEnoughBankFailsOnTheUnconfirmedPass() throws Exception {
        seedClan(1, "Alfa", 1_000L);
        Result<ClanRenameService.Quote> r = svc.rename(actor(1000), "Gamma Nuevo", false).get();
        err(r, ErrorCode.INSUFFICIENT_FUNDS);
        assertEquals("bank:" + COST, detail(r));
        err(svc.rename(actor(1000), "Gamma Nuevo", true).get(), ErrorCode.INSUFFICIENT_FUNDS);
        assertEquals("Alfa", clan(1).name());
        assertEquals(1_000L, clan(1).bankDep());
        assertEquals(0L, renameAudits());
    }

    @Test
    void capitalisationOnlyChangeKeepsTheKeyAndIsAllowed() throws Exception {
        seedClan(1, "Alfa", 200_000L);
        Result<ClanRenameService.Quote> r = svc.rename(actor(1000), "ALFA", true).get();
        assertTrue(r instanceof Result.Ok, () -> "expected Ok but got " + r);
        ClanRow c = clan(1);
        assertEquals("ALFA", c.name());
        assertEquals(TagSanitizer.skeleton("Alfa"), c.nameKey());
        assertEquals(200_000L - COST, c.bankDep());
        // the identical name is refused
        now += 31 * DAY;
        Result<ClanRenameService.Quote> same = svc.rename(actor(1000), "ALFA", true).get();
        err(same, ErrorCode.INVALID_NAME);
        assertEquals("rename_same", detail(same));
    }
}
