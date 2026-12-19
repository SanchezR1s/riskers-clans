package com.cobblegames.clans.db;

import java.sql.SQLException;

/** Body of a transaction. May be re-run after a deadlock retry, so keep in-memory side effects out of it (do them after the future completes). */
@FunctionalInterface
public interface TxBody<T> {
    T run(Tx tx) throws SQLException;
}
