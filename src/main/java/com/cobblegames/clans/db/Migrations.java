package com.cobblegames.clans.db;

import java.util.List;

/** The ordered list this jar understands. Add a line per release; never edit a shipped file, add V00N. */
public final class Migrations {
    private Migrations() {}

    public static final List<Migration> ALL = List.of(
            new Migration(1, "initial", "/db/migrations/V001__initial.sql"),
            new Migration(2, "ledger_index", "/db/migrations/V002__ledger_index.sql"),
            new Migration(3, "shared_claims", "/db/migrations/V003__shared_claims.sql")
    );

    /** Highest schema version this jar understands. A DB above this puts the node in READ_ONLY (T21). */
    public static int latest() { return ALL.get(ALL.size() - 1).version(); }
}
