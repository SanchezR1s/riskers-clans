package com.cobblegames.clans.node;

import com.cobblegames.clans.admin.AdminService;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.bank.ClanCreationService;
import com.cobblegames.clans.command.ConfirmationStore;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.JdbcDatabase;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.membership.ClanService;
import com.cobblegames.clans.peer.PermissionsPort;
import com.cobblegames.clans.peer.Peers;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tag.TagService;
import com.cobblegames.clans.tax.TaxEngine;
import com.cobblegames.clans.week.WeeklyService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots the real ModuleList (minus the pb4 display registrar, which needs a Minecraft bootstrap) against H2 in MariaDB mode, the way NodeRuntime does:
 * init in order on the DB thread, start, check the services every other layer looks up, stop. Catches a missing registry entry or init-order bug.
 */
class ModuleWiringH2Test {
    @TempDir Path dir;

    @Test
    void everyModuleInitialisesAndRegistersItsServices() throws Exception {
        Files.writeString(dir.resolve("config.json"), "{\"nodeMode\":\"FULL\",\"nodeId\":\"wiring\"}", StandardCharsets.UTF_8);
        ConfigManager cm = new ConfigManager(dir);
        cm.loadInitial();

        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:clans_wiring;MODE=MariaDB;DB_CLOSE_DELAY=-1");
        String sql = "";
        for (String f : new String[] {"V001__initial", "V003__shared_claims"}) {
            try (InputStream in = ModuleWiringH2Test.class.getResourceAsStream("/db/migrations/" + f + ".sql")) {
                sql += new String(in.readAllBytes(), StandardCharsets.UTF_8) + "\n";
            }
        }
        DbExecutor exec = new DbExecutor();
        List<String> failures = new ArrayList<>();
        ServiceRegistry services = new ServiceRegistry();
        List<ClansModule> started = new ArrayList<>();
        try {
            try (Connection c = h2.getConnection()) {
                for (String stmt : SqlSplitter.split(sql)) {
                    try (Statement st = c.createStatement()) { st.execute(stmt); }
                }
            }
            DbClock clock = new DbClock();
            JdbcDatabase db = new JdbcDatabase(wrapClock(h2), exec, clock, "wiring");
            Peers peers = Peers.none(new PermissionsPort() {
                @Override public boolean has(net.minecraft.server.command.ServerCommandSource s, String node, int level) { return false; }
                @Override public boolean has(UUID player, String node) { return false; }
            });
            exec.run(() -> {
                try (Connection c = wrapClock(h2).getConnection()) { clock.measure(c); }
                ModuleContext ctx = new ModuleContext(cm, db, JdbcDaos.create(), new SnapshotHolder(), new SettingsHolder(), peers, "boot");
                for (ClansModule m : ModuleList.all()) {
                    if (!m.enabledFor(cm.current()) || m.key().equals("display")) continue;
                    try {
                        m.init(ctx, services);
                        started.add(m);
                    } catch (Throwable t) {
                        failures.add(m.key() + ": " + t);
                    }
                }
                for (ClansModule m : started) {
                    try { m.start(ctx, services); } catch (Throwable t) { failures.add(m.key() + " start: " + t); }
                }
            }).get();
            assertTrue(failures.isEmpty(), "module failures: " + failures);
            for (Class<?> type : new Class<?>[] {SyncService.class, AuditLog.class, ClanService.class, BankService.class, ClanCreationService.class,
                    TaxEngine.class, com.cobblegames.clans.claims.SharedClaimService.class, TagService.class, WeeklyService.class, PrizeService.class, AdminService.class, Notifier.class, ConfirmationStore.class}) {
                assertTrue(services.find(type).isPresent(), "service not registered: " + type.getSimpleName());
            }
            assertEquals(com.cobblegames.clans.node.NodeMode.FULL, cm.current().nodeMode);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) {
                try { started.get(i).stop(); } catch (Throwable ignored) { }
            }
            exec.close();
        }
    }

    /** Same widening as the sync H2 test: H2 types UNIX_TIMESTAMP(NOW(3)) * 1000 as INTEGER and overflows in 2026; MariaDB does not. */
    private static javax.sql.DataSource wrapClock(JdbcDataSource h2) {
        return new javax.sql.DataSource() {
            @Override public Connection getConnection() throws java.sql.SQLException { return wrap(h2.getConnection()); }
            @Override public Connection getConnection(String u, String p) throws java.sql.SQLException { return getConnection(); }
            @Override public java.io.PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter(java.io.PrintWriter out) { }
            @Override public void setLoginTimeout(int seconds) { }
            @Override public int getLoginTimeout() { return 0; }
            @Override public java.util.logging.Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException { throw new java.sql.SQLFeatureNotSupportedException(); }
            @Override public <T> T unwrap(Class<T> iface) throws java.sql.SQLException { throw new java.sql.SQLException("no"); }
            @Override public boolean isWrapperFor(Class<?> iface) { return false; }
        };
    }

    private static Connection wrap(Connection real) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(ModuleWiringH2Test.class.getClassLoader(), new Class<?>[] {Connection.class},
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
        return (Statement) java.lang.reflect.Proxy.newProxyInstance(ModuleWiringH2Test.class.getClassLoader(), new Class<?>[] {Statement.class},
                (proxy, m, args) -> {
                    try {
                        Object[] a = args;
                        if (m.getName().equals("executeQuery") && a != null && a.length == 1 && a[0] instanceof String s
                                && s.contains("UNIX_TIMESTAMP(NOW(3)) * 1000")) {
                            a = new Object[] {s.replace("* 1000", "* CAST(1000 AS BIGINT)").replace("AS SIGNED", "AS BIGINT")};
                        }
                        return m.invoke(real, a);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
