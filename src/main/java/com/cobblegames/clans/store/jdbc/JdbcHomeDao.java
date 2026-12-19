package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.store.HomeDao;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;

/** clan_meta rows {@code home:<clanId>}. No schema change on purpose (see ClanHome). */
public final class JdbcHomeDao implements HomeDao {
    private static String key(long clanId) { return "home:" + clanId; }

    @Override public Optional<String> get(Tx tx, long clanId) throws SQLException { return Meta.get(tx, key(clanId)); }

    @Override public void put(Tx tx, long clanId, String json) throws SQLException { Meta.set(tx, key(clanId), json); }

    @Override
    public boolean delete(Tx tx, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_meta WHERE meta_key=?")) {
            ps.setString(1, key(clanId));
            return ps.executeUpdate() > 0;
        }
    }
}
