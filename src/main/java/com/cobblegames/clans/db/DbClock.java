package com.cobblegames.clans.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DB time (design 3.3): leases, weeks, expiries, cooldowns and watermarks all use UNIX_TIMESTAMP(NOW(3)) of the database server.
 * The node measures its offset on every poll and uses it locally, so an event needs no query to know its week. Never the raw JVM clock.
 */
public final class DbClock {
    private final AtomicLong offsetMs = new AtomicLong(0);
    private volatile boolean measured = false;

    /** Epoch seconds in DB time. Safe from any thread (just a read and an add). */
    public long nowSeconds() { return nowMillis() / 1000L; }
    public long nowMillis() { return System.currentTimeMillis() + offsetMs.get(); }
    public boolean measured() { return measured; }

    /** DB thread: call on every poll. */
    public void measure(Connection c) throws SQLException {
        long before = System.currentTimeMillis();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)")) {
            rs.next();
            long dbMs = rs.getLong(1);
            long after = System.currentTimeMillis();
            offsetMs.set(dbMs - (before + (after - before) / 2));
            measured = true;
        }
    }

    /** For unit tests. */
    public void setOffsetForTest(long ms) { offsetMs.set(ms); measured = true; }
}
