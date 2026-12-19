package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.node.MainThread;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Blocking bridge used ONLY by the RiskersClans-Week thread (the weekly scheduler and the close steps, whose CloseStepHandler.run contract is
 * synchronous). It waits for a transaction that runs on the DB thread. Refuses to run on the server thread or on the DB thread itself (which would
 * deadlock), so a wrong call fails loudly in tests instead of freezing the server.
 */
final class DbCalls {
    private DbCalls() {}

    static final long TIMEOUT_S = 180L;

    static <T> T tx(Database db, TxBody<T> body) throws Exception {
        guard(db);
        try {
            return db.tx(body).get(TIMEOUT_S, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception ex) throw ex;
            if (c instanceof Error er) throw er;
            throw e;
        }
    }

    static <T> T read(Database db, TxBody<T> body) throws Exception {
        guard(db);
        try {
            return db.read(body).get(TIMEOUT_S, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception ex) throw ex;
            if (c instanceof Error er) throw er;
            throw e;
        }
    }

    private static void guard(Database db) {
        if (MainThread.isMain()) throw new IllegalStateException("blocking DB call on the server thread");
        if (db.executor().isCurrent()) throw new IllegalStateException("blocking DB call on the DB thread (deadlock)");
    }
}
