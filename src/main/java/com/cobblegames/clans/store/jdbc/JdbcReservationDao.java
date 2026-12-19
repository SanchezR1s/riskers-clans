package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.NameReservation;
import com.cobblegames.clans.store.ReservationDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * clan_name_reservations. A reservation holds BOTH keys (name_key is the PK, tag_key is UNIQUE) so the pair is claimed atomically by one INSERT.
 * Any row in clans (including DISBANDED, whose keys stay reserved until the disband service frees them) also blocks the keys.
 */
public final class JdbcReservationDao implements ReservationDao {
    /**
     * @return true when the pair is now reserved for {@code r.clanId()}. Retrying with the SAME clan id refreshes the deadline and returns true
     *         (idempotent creation retry); any other holder of either key, or a clans row using either key, returns false.
     */
    @Override
    public boolean reserve(Tx tx, NameReservation r) throws SQLException {
        long now = tx.now();
        // 1. free expired reservations that hold either key
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "DELETE FROM clan_name_reservations WHERE (name_key=? OR tag_key=?) AND until_ts>0 AND until_ts<=?")) {
            ps.setString(1, r.nameKey());
            ps.setString(2, r.tagKey());
            ps.setLong(3, now);
            ps.executeUpdate();
        }
        // 2. a clans row (live or disbanded) using either key blocks us
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT 1 FROM clans WHERE name_key=? OR tag_key=?")) {
            ps.setString(1, r.nameKey());
            ps.setString(2, r.tagKey());
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return false; }
        }
        // 3. a live reservation by someone else blocks us; by the same clan it is a retry
        boolean ours = false;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, name_key, tag_key FROM clan_name_reservations WHERE name_key=? OR tag_key=?")) {
            ps.setString(1, r.nameKey());
            ps.setString(2, r.tagKey());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getLong(1) != r.clanId() || !r.nameKey().equals(rs.getString(2)) || !r.tagKey().equals(rs.getString(3))) return false;
                    ours = true;
                }
            }
        }
        if (ours) {
            try (PreparedStatement ps = tx.conn().prepareStatement(
                    "UPDATE clan_name_reservations SET until_ts=?, uuid=? WHERE name_key=? AND clan_id=?")) {
                ps.setLong(1, r.until());
                ps.setString(2, Sql.str(r.uuid()));
                ps.setString(3, r.nameKey());
                ps.setLong(4, r.clanId());
                ps.executeUpdate();
            }
            return true;
        }
        // 4. claim; a concurrent winner shows up as a duplicate key
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_name_reservations(name_key, tag_key, clan_id, uuid, until_ts) VALUES(?,?,?,?,?)")) {
            ps.setString(1, r.nameKey());
            ps.setString(2, r.tagKey());
            ps.setLong(3, r.clanId());
            ps.setString(4, Sql.str(r.uuid()));
            ps.setLong(5, r.until());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (Sql.isDuplicate(e)) return false;
            throw e;
        }
    }

    @Override
    public Optional<NameReservation> byClanId(Tx tx, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT name_key, tag_key, clan_id, uuid, until_ts FROM clan_name_reservations WHERE clan_id=?")) {
            ps.setLong(1, clanId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new NameReservation(rs.getString(1), rs.getString(2), rs.getLong(3), Sql.uuidOrZero(rs.getString(4)), rs.getLong(5)));
            }
        }
    }

    @Override
    public void release(Tx tx, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_name_reservations WHERE clan_id=?")) {
            ps.setLong(1, clanId);
            ps.executeUpdate();
        }
    }
}
