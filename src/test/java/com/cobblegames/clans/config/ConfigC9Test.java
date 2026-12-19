package com.cobblegames.clans.config;

import com.cobblegames.clans.command.PermissionNodes;
import com.cobblegames.clans.db.MariaDbPool;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** C9 config.json additions: permissions, courier.parse, db.pool, node, luckperms, sync.* (all live). */
class ConfigC9Test {
    @TempDir Path dir;

    private ConfigManager manager() throws Exception {
        ConfigManager cm = new ConfigManager(dir);
        ClansConfig c = new ClansConfig();
        c.nodeId = "test";
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        cm.loadInitial();
        return cm;
    }

    private List<String> reloadWith(ConfigManager cm, Consumer<ClansConfig> edit) throws Exception {
        ClansConfig c = ConfigManager.parseString(ConfigManager.GSON.toJson(cm.current()));
        edit.accept(c);
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(c));
        return cm.reload();
    }

    private static ClansConfig base() { ClansConfig c = new ClansConfig(); c.nodeId = "t"; return c; }

    @Test
    void defaultsAreTheOldLiterals() {
        ClansConfig c = base();
        assertEquals("riskers_clans.use", c.permissions.use);
        assertTrue(c.permissions.useDefault);
        assertEquals("riskers_clans.admin", c.permissions.admin);
        assertEquals(2, c.permissions.adminOpLevel);
        assertEquals("server=survival", c.luckperms.defaultContext);
        assertEquals(15, c.node.bootRetrySeconds);
        assertEquals(8, c.node.stopWaitSeconds);
        assertEquals(300, c.db.pool.maxLifetimeSeconds);
        assertEquals(120, c.db.pool.idleTimeoutSeconds);
        assertEquals(5000, c.db.pool.connectionTimeoutMs);
        assertEquals(3000, c.db.pool.validationTimeoutMs);
        assertEquals(3, c.db.pool.txRetries);
        assertEquals(1500, c.courier.parse.settleMs);
        assertEquals(90, c.courier.parse.retryLimitMinuteSeconds);
        assertEquals(1200, c.courier.parse.retryLimitHourSeconds);
        assertEquals(3600, c.courier.parse.retryLimitDefaultSeconds);
        assertEquals(600, c.courier.parse.retryNoNodeSeconds);
        assertEquals(1800, c.courier.parse.retryOfflineSeconds);
        assertEquals(30, c.sync.heartbeatSeconds);
        assertEquals(120, c.sync.maintenanceFirstSeconds);
        assertEquals(600, c.sync.maintenanceEverySeconds);
        assertEquals(0, c.sync.autoReloadSeconds);
        assertTrue(c.validate().isEmpty(), c.validate().toString());
        // an OLD config.json without any of the new blocks keeps the defaults
        ClansConfig old = ConfigManager.parseString("{\"nodeId\":\"x\",\"nodeMode\":\"FULL\"}");
        assertEquals("riskers_clans.admin", old.permissions.admin);
        assertEquals(300, old.db.pool.maxLifetimeSeconds);
        assertTrue(old.validate().isEmpty());
    }

    @Test
    void permissionTypoKeepsTheOldValueAndAValidChangeIsLive() throws Exception {
        ConfigManager cm = manager();
        List<String> bad = reloadWith(cm, c -> c.permissions.admin = "Riskers Clans!admin");
        assertTrue(bad.stream().anyMatch(l -> l.startsWith("ERROR config.json") && l.contains("permissions.admin")), bad.toString());
        assertEquals("riskers_clans.admin", cm.current().permissions.admin);
        assertTrue(ConfigManager.hasErrors(reloadWith(cm, c -> c.permissions.adminOpLevel = 9)));
        assertEquals(2, cm.current().permissions.adminOpLevel);

        PermissionNodes.source(cm::current);
        String before = PermissionNodes.fingerprint();
        List<String> ok = reloadWith(cm, c -> { c.permissions.admin = "clans.staff"; c.permissions.adminOpLevel = 3; c.permissions.useDefault = false; });
        assertFalse(ConfigManager.hasErrors(ok), ok.toString());
        assertEquals("clans.staff", cm.current().permissions.admin);
        assertEquals(3, cm.current().permissions.adminOpLevel);
        assertNotEquals(before, PermissionNodes.fingerprint(), "the command tree must be resent when the nodes change");
        assertEquals("riskers_clans.use|false|clans.staff|3", PermissionNodes.fingerprint());
        PermissionNodes.source(() -> null);
    }

    @Test
    void invalidRegexInCourierParseRejectsTheReload() throws Exception {
        ConfigManager cm = manager();
        List<String> r = reloadWith(cm, c -> c.courier.parse.sentPattern = "sent (unclosed");
        assertTrue(r.stream().anyMatch(l -> l.startsWith("ERROR config.json") && l.contains("courier.parse.sentPattern")), r.toString());
        assertEquals(new ClansConfig.Parse().sentPattern, cm.current().courier.parse.sentPattern);
        List<String> ok = reloadWith(cm, c -> { c.courier.parse.sentPattern = "enviado\\s+a\\s+1"; c.courier.parse.settleMs = 800; });
        assertFalse(ConfigManager.hasErrors(ok), ok.toString());
        assertTrue(cm.current().courier.parse.sent().matcher("Enviado a 1 jugador").find());
        assertEquals(800, cm.current().courier.parse.settleMs);
    }

    @Test
    void rangesAreEnforcedWithSpanishLines() throws Exception {
        ConfigManager cm = manager();
        for (Consumer<ClansConfig> bad : List.<Consumer<ClansConfig>>of(
                c -> c.db.pool.maxLifetimeSeconds = 5, c -> c.db.pool.idleTimeoutSeconds = 400, c -> c.db.pool.validationTimeoutMs = 9000,
                c -> c.db.pool.txRetries = 0, c -> c.node.bootRetrySeconds = 1, c -> c.node.stopWaitSeconds = 60,
                c -> c.sync.heartbeatSeconds = 1, c -> c.sync.autoReloadSeconds = 5, c -> c.sync.snapshotSeconds = 1,
                c -> c.luckperms.defaultContext = "survival", c -> c.courier.parse.settleMs = 1)) {
            List<String> r = reloadWith(cm, bad);
            assertTrue(ConfigManager.hasErrors(r), r.toString());
        }
        assertEquals(300, cm.current().db.pool.maxLifetimeSeconds);
        assertEquals(30, cm.current().sync.heartbeatSeconds);
    }

    @Test
    void syncPeriodsAndCourierEnabledAreLiveNotRestartOnly() throws Exception {
        ConfigManager cm = manager();
        List<String> r = reloadWith(cm, c -> {
            c.sync.pollSeconds = 9; c.sync.reconcileMinutes = 7; c.sync.snapshotSeconds = 90; c.sync.snapshotFile = false;
            c.sync.heartbeatSeconds = 20; c.courier.enabled = true; c.courier.perMinute = 9;
            c.luckperms.defaultContext = "server=survival2;world=x"; c.node.bootRetrySeconds = 30;
        });
        assertFalse(ConfigManager.hasErrors(r), r.toString());
        assertFalse(r.stream().anyMatch(l -> l.startsWith("IGNORADO")), r.toString());
        assertEquals(9, cm.current().sync.pollSeconds);
        assertEquals(7, cm.current().sync.reconcileMinutes);
        assertFalse(cm.current().sync.snapshotFile);
        assertTrue(cm.current().courier.enabled);
        assertEquals(30, cm.current().node.bootRetrySeconds);
        // still restart-only
        List<String> r2 = reloadWith(cm, c -> { c.redis.port = 1; c.timezone = "Europe/Madrid"; });
        assertTrue(r2.stream().anyMatch(l -> l.startsWith("IGNORADO redis.port")), r2.toString());
        assertTrue(r2.stream().anyMatch(l -> l.startsWith("IGNORADO timezone")), r2.toString());
    }

    @Test
    void afterApplyHooksRunOnlyOnSuccessAndAFailingHookIsReported() throws Exception {
        ConfigManager cm = manager();
        int[] n = {0};
        cm.afterApply(() -> n[0]++);
        cm.afterApply(() -> { throw new IllegalStateException("roto"); });
        List<String> ok = cm.reload();
        assertEquals(1, n[0]);
        assertTrue(ok.stream().anyMatch(l -> l.startsWith("ERROR despues de aplicar")), ok.toString());
        reloadWith(cm, c -> c.node.bootRetrySeconds = 1);   // rejected
        assertEquals(1, n[0], "no hook after a rejected reload");
    }

    @Test
    void hikariNumbersAreAppliedToARunningPoolWithoutRebuild() {
        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl("jdbc:h2:mem:c9pool;MODE=MariaDB");
        hc.setInitializationFailTimeout(-1);
        hc.setMaxLifetime(300_000L);
        hc.setIdleTimeout(120_000L);
        hc.setConnectionTimeout(5000);
        hc.setValidationTimeout(3000);
        try (HikariDataSource ds = new HikariDataSource(hc)) {
            ClansConfig.Pool p = new ClansConfig.Pool();
            assertTrue(MariaDbPool.apply(ds, p).isEmpty(), "defaults change nothing");
            p.maxLifetimeSeconds = 600;
            p.idleTimeoutSeconds = 300;
            p.connectionTimeoutMs = 8000;
            p.validationTimeoutMs = 2000;
            List<String> changed = MariaDbPool.apply(ds, p);
            assertEquals(4, changed.size(), changed.toString());
            assertEquals(600_000L, ds.getHikariConfigMXBean().getMaxLifetime());
            assertEquals(300_000L, ds.getHikariConfigMXBean().getIdleTimeout());
            assertEquals(8000L, ds.getHikariConfigMXBean().getConnectionTimeout());
            assertEquals(2000L, ds.getHikariConfigMXBean().getValidationTimeout());
            p.maxLifetimeSeconds = 60;
            p.idleTimeoutSeconds = 30;   // lowering both: order must not trip Hikari
            MariaDbPool.apply(ds, p);
            assertEquals(60_000L, ds.getHikariConfigMXBean().getMaxLifetime());
            assertEquals(30_000L, ds.getHikariConfigMXBean().getIdleTimeout());
        }
    }
}
