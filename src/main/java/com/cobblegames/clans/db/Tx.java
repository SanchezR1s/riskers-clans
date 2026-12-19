package com.cobblegames.clans.db;

import java.sql.Connection;

/**
 * One open transaction, valid ONLY inside the TxBody that received it, on the DB thread. DAO methods take a Tx so a service
 * composes several DAO calls into one atomic unit (design 6.9: tax payment + ledger insert in a single commit).
 */
public interface Tx {
    Connection conn();
    /** DB time in epoch seconds (offset-corrected, never the JVM clock raw). */
    long now();
    /** Stable node id (config nodeId) for ledger.node, jobs.owner_node, audit.node. */
    String node();
}
