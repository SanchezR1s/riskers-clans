package com.cobblegames.clans.db;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;

/** Database over a DataSource, bound to the DbExecutor. The only class that calls getConnection(). */
public final class JdbcDatabase implements Database {
    private final DataSource ds;
    private final DbExecutor exec;
    private final DbClock clock;
    private final String node;

    public JdbcDatabase(DataSource ds, DbExecutor exec, DbClock clock, String node) {
        this.ds = ds; this.exec = exec; this.clock = clock; this.node = node;
    }

    @Override public <T> CompletableFuture<T> tx(TxBody<T> body) { return exec.submit(() -> run(body, true)); }
    @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return exec.submit(() -> run(body, false)); }
    @Override public DbExecutor executor() { return exec; }
    @Override public DbClock clock() { return clock; }
    @Override public String nodeId() { return node; }

    /** db.pool.txRetries (live, config.json); 3 when no config is published. */
    private static int txRetries() {
        var cm = com.cobblegames.clans.ClansMod.config();
        var c = cm == null ? null : cm.current();
        return c == null || c.db == null || c.db.pool == null ? 3 : c.db.pool.txRetries;
    }

    private <T> T run(TxBody<T> body, boolean transactional) throws Exception {
        exec.assertOnDbThread();
        int attempt = 0;
        while (true) {
            try (Connection c = ds.getConnection()) {
                c.setAutoCommit(!transactional);
                Tx tx = new Tx() {
                    @Override public Connection conn() { return c; }
                    @Override public long now() { return clock.nowSeconds(); }
                    @Override public String node() { return node; }
                };
                try {
                    T r = body.run(tx);
                    if (transactional) c.commit();
                    return r;
                } catch (Throwable t) {
                    if (transactional) { try { c.rollback(); } catch (SQLException ignored) { } }
                    throw t;
                }
            } catch (SQLException e) {
                if (retryable(e) && ++attempt < txRetries()) continue;
                throw e;
            }
        }
    }

    /** 40001 serialization failure and 40XXX deadlock; MariaDB error 1213 (deadlock) and 1205 (lock wait timeout). */
    static boolean retryable(SQLException e) {
        String st = e.getSQLState();
        return (st != null && st.startsWith("40")) || e.getErrorCode() == 1213 || e.getErrorCode() == 1205;
    }
}
