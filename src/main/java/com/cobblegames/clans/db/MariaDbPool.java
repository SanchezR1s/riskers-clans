package com.cobblegames.clans.db;

import com.cobblegames.clans.config.ClansConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.mariadb.jdbc.MariaDbDataSource;

import java.sql.SQLException;

/** Small Hikari pool (2 display / 3 full). Driver and Hikari are shaded under com.cobblegames.clans.shaded.* (build.gradle). */
public final class MariaDbPool {
    private MariaDbPool() {}

    /** Connections older than this are retired (zombie-pool history with LuckPerms: keepalive + short lifetime). */
    public static final long MAX_LIFETIME_MS = 5 * 60_000L;
    /** Surplus idle connections (above minimumIdle 1) are closed after this; Hikari warns and ignores it unless it is below maxLifetime. */
    public static final long IDLE_TIMEOUT_MS = 2 * 60_000L;

    public static HikariDataSource create(ClansConfig c) throws SQLException {
        ClansConfig.Db d = c.db;
        String url = "jdbc:mariadb://" + d.host + ":" + d.port + "/" + d.database
                + "?connectTimeout=" + d.connectTimeoutMs + "&socketTimeout=" + d.socketTimeoutMs
                + "&useServerPrepStmts=false&useSsl=" + d.tls + (d.tls ? "&trustServerCertificate=true" : "");
        MariaDbDataSource ds = new MariaDbDataSource(url);
        ds.setUser(d.user);
        ds.setPassword(d.password);

        HikariConfig hc = new HikariConfig();
        hc.setPoolName("riskers-clans-pool");
        hc.setDataSource(ds);
        hc.setMaximumPoolSize(Math.max(1, c.effectivePoolSize()));
        hc.setMinimumIdle(1);
        hc.setConnectionTimeout(d.pool.connectionTimeoutMs);
        hc.setValidationTimeout(d.pool.validationTimeoutMs);
        hc.setIdleTimeout(d.pool.idleTimeoutSeconds * 1000L);   // must stay below maxLifetime (validated), otherwise Hikari logs a warning
        hc.setMaxLifetime(d.pool.maxLifetimeSeconds * 1000L);
        hc.setKeepaliveTime(60_000L);
        hc.setInitializationFailTimeout(-1);  // boot with the DB down: serve the snapshot file, retry in the background
        return new HikariDataSource(hc);
    }

    /**
     * C9: applies the live pool numbers to a RUNNING pool through the Hikari MXBean (no rebuild). Order matters: Hikari rejects an idle timeout
     * that is not below the max lifetime, so the two are set in the safe order for the direction of the change. keepaliveTime, size and the
     * connection URL are not changeable on a running pool (restart-only). Returns the list of settings it changed.
     */
    public static java.util.List<String> apply(HikariDataSource ds, ClansConfig.Pool p) {
        java.util.List<String> changed = new java.util.ArrayList<>();
        var mx = ds.getHikariConfigMXBean();
        long life = p.maxLifetimeSeconds * 1000L, idle = p.idleTimeoutSeconds * 1000L;
        if (idle > mx.getMaxLifetime()) { if (life != mx.getMaxLifetime()) { mx.setMaxLifetime(life); changed.add("maxLifetime"); } }
        if (idle != mx.getIdleTimeout()) { mx.setIdleTimeout(idle); changed.add("idleTimeout"); }
        if (life != mx.getMaxLifetime()) { mx.setMaxLifetime(life); changed.add("maxLifetime"); }
        if (mx.getConnectionTimeout() != p.connectionTimeoutMs) { mx.setConnectionTimeout(p.connectionTimeoutMs); changed.add("connectionTimeout"); }
        if (mx.getValidationTimeout() != p.validationTimeoutMs) { mx.setValidationTimeout(p.validationTimeoutMs); changed.add("validationTimeout"); }
        return changed;
    }
}
