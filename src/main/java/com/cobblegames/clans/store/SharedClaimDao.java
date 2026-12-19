package com.cobblegames.clans.store;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.SharedClaim;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** clan_shared_claims. Same rules as every DAO here: runs inside the Tx of the surrounding Database.tx/read body, on the DB thread. */
public interface SharedClaimDao {
    Optional<SharedClaim> find(Tx tx, String serverId, UUID claimId) throws java.sql.SQLException;
    /** Every share of one server (the access index is built from this). */
    List<SharedClaim> byServer(Tx tx, String serverId) throws java.sql.SQLException;
    int countByOwner(Tx tx, String serverId, UUID owner) throws java.sql.SQLException;
    /** Insert, or replace owner/clan/labels of an existing row (created_at is kept). */
    void upsert(Tx tx, SharedClaim c) throws java.sql.SQLException;
    boolean delete(Tx tx, String serverId, UUID claimId) throws java.sql.SQLException;
    /** Shares of this server whose owner is no longer a member of the clan they were shared with (left, kicked, clan disbanded). */
    List<SharedClaim> orphans(Tx tx, String serverId) throws java.sql.SQLException;
}
