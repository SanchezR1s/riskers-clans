package com.cobblegames.clans.node;

/** Coarse health shown by /clanadmin nodos and used by commands to answer in Spanish without touching the DB. */
public enum NodeState {
    /** Pool/migrations/first full load still running. Commands answer "en mantenimiento". */
    BOOTING,
    /** Normal. */
    READY,
    /** DB unreachable: cache is served, writes are refused (design 3.3). */
    DB_DOWN,
    /** DB schema newer than this jar (T21) or readOnly flag or frozen_all: display only. */
    READ_ONLY,
    /** Pool could not start at all and there is no snapshot: silent no-op. */
    DISABLED
}
