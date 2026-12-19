package com.cobblegames.clans.db;

import java.util.concurrent.CompletableFuture;

/**
 * The only door to JDBC. Every method returns immediately; the body runs on the single RiskersClans-DB thread.
 * Failure modes: DB unreachable completes the future exceptionally (see {@link #isUnavailable}); services map that to
 * ErrorCode.MAINTENANCE. NEVER call get()/join() on these futures from the server thread.
 */
public interface Database {
    /** Read-write transaction, commit on return, rollback on throw, up to 3 attempts on deadlock/serialization failure. */
    <T> CompletableFuture<T> tx(TxBody<T> body);
    /** Auto-commit read. Same thread rule. */
    <T> CompletableFuture<T> read(TxBody<T> body);
    DbExecutor executor();
    DbClock clock();
    String nodeId();

    static boolean isUnavailable(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof java.sql.SQLTransientConnectionException || c instanceof java.sql.SQLNonTransientConnectionException
                    || c instanceof java.sql.SQLTimeoutException || c instanceof java.util.concurrent.RejectedExecutionException) return true;
            if (c.getCause() == c) break;
        }
        return false;
    }
}
