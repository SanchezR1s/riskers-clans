package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.store.PlayerDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/** clan_players: facts about every player, with or without a clan. The only table DISPLAY nodes write besides clan_nodes. */
public final class JdbcPlayerDao implements PlayerDao {
    @Override
    public Optional<PlayerRow> byUuid(Tx tx, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT uuid, name_cache, online_mode, playtime_s, last_seen FROM clan_players WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new PlayerRow(Sql.uuidOrZero(rs.getString(1)), Sql.nz(rs.getString(2)), rs.getBoolean(3),
                        rs.getLong(4), rs.getLong(5)));
            }
        }
    }

    /** Upsert. A blank name never overwrites a known one; a negative delta is ignored. last_seen only moves forward. */
    @Override
    public void touch(Tx tx, UUID uuid, String name, boolean onlineMode, long deltaPlaytimeSeconds) throws SQLException {
        long now = tx.now();
        long delta = Math.max(0L, deltaPlaytimeSeconds);
        String n = name == null ? "" : name;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_players(uuid, name_cache, online_mode, playtime_s, last_seen) VALUES(?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE "
                        + "name_cache = CASE WHEN VALUES(name_cache) = '' THEN name_cache ELSE VALUES(name_cache) END, "
                        + "online_mode = VALUES(online_mode), "
                        + "playtime_s = playtime_s + VALUES(playtime_s), "
                        + "last_seen = GREATEST(last_seen, VALUES(last_seen))")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, n);
            ps.setBoolean(3, onlineMode);
            ps.setLong(4, delta);
            ps.setLong(5, now);
            ps.executeUpdate();
        }
    }
}
