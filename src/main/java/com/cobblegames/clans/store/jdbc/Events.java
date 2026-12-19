package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.EventKind;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** The single place that writes clan_events, shared by every DAO that bumps a clan version. */
final class Events {
    private Events() {}

    static long append(Tx tx, long clanId, EventKind kind, long version) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_events(clan_id, kind, version, ts) VALUES(?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, clanId);
            ps.setString(2, kind.name());
            ps.setLong(3, version);
            ps.setLong(4, tx.now());
            ps.executeUpdate();
            try (ResultSet k = ps.getGeneratedKeys()) { return k.next() ? k.getLong(1) : 0L; }
        }
    }
}
