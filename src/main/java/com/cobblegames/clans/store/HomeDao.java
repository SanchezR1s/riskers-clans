package com.cobblegames.clans.store;

import com.cobblegames.clans.db.Tx;

import java.util.Optional;

/** Clan base rows in clan_meta (key {@code home:<clanId>}). Same rules as every DAO here: inside the Tx of the surrounding body, DB thread. */
public interface HomeDao {
    Optional<String> get(Tx tx, long clanId) throws java.sql.SQLException;
    void put(Tx tx, long clanId, String json) throws java.sql.SQLException;
    boolean delete(Tx tx, long clanId) throws java.sql.SQLException;
}
