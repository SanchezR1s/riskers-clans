package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.store.MemberDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * clan_members. Rows are joined with clan_players so lastSeen / playtime / name are the freshest known values even on nodes whose DB
 * user can only write clan_players (LastSeenWriter never touches clan_members).
 * Membership changes do not bump the clan version here: the calling service calls ClanDao.touch(.., MEMBERS) in the same transaction.
 */
public final class JdbcMemberDao implements MemberDao {
    private static final String SELECT = "SELECT m.uuid AS uuid, m.clan_id AS clan_id, m.role AS role, m.joined_at AS joined_at,"
            + " GREATEST(m.last_seen, COALESCE(p.last_seen, 0)) AS last_seen,"
            + " CASE WHEN p.name_cache IS NULL OR p.name_cache = '' THEN m.name_cache ELSE p.name_cache END AS name_cache,"
            + " m.online_mode AS online_mode, GREATEST(m.playtime_s, COALESCE(p.playtime_s, 0)) AS playtime_s"
            + " FROM clan_members m LEFT JOIN clan_players p ON p.uuid = m.uuid";

    @Override
    public Optional<MemberRow> byUuid(Tx tx, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE m.uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(map(rs)) : Optional.empty(); }
        }
    }

    @Override
    public List<MemberRow> byClan(Tx tx, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE m.clan_id=? ORDER BY m.joined_at, m.uuid")) {
            ps.setLong(1, clanId);
            return list(ps);
        }
    }

    @Override
    public List<MemberRow> all(Tx tx) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " ORDER BY m.clan_id, m.joined_at, m.uuid")) {
            return list(ps);
        }
    }

    @Override
    public List<MemberRow> byClanIds(Tx tx, Collection<Long> clanIds) throws SQLException {
        List<MemberRow> out = new ArrayList<>();
        for (List<Long> chunk : Sql.chunks(clanIds, Sql.IN_CHUNK)) {
            try (PreparedStatement ps = tx.conn().prepareStatement(
                    SELECT + " WHERE m.clan_id IN (" + Sql.marks(chunk.size()) + ") ORDER BY m.clan_id, m.joined_at, m.uuid")) {
                Sql.setLongs(ps, 1, chunk);
                out.addAll(list(ps));
            }
        }
        return out;
    }

    @Override
    public int count(Tx tx, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_members WHERE clan_id=?")) {
            ps.setLong(1, clanId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        }
    }

    @Override
    public boolean insert(Tx tx, MemberRow r) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_members(uuid, clan_id, role, joined_at, last_seen, name_cache, online_mode, playtime_s) VALUES(?,?,?,?,?,?,?,?)")) {
            ps.setString(1, r.uuid().toString());
            ps.setLong(2, r.clanId());
            ps.setString(3, r.role().name());
            ps.setLong(4, r.joinedAt());
            ps.setLong(5, r.lastSeen());
            ps.setString(6, Sql.nz(r.nameCache()));
            ps.setBoolean(7, r.onlineMode());
            ps.setLong(8, r.playtimeS());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (Sql.isDuplicate(e)) return false;
            throw e;
        }
    }

    @Override
    public boolean delete(Tx tx, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_members WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public boolean setRole(Tx tx, UUID uuid, ClanRole role) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_members SET role=? WHERE uuid=?")) {
            ps.setString(1, role.name());
            ps.setString(2, uuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    private static List<MemberRow> list(PreparedStatement ps) throws SQLException {
        List<MemberRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        }
        return out;
    }

    private static MemberRow map(ResultSet rs) throws SQLException {
        return new MemberRow(Sql.uuidOrZero(rs.getString("uuid")), rs.getLong("clan_id"),
                Sql.enumOf(ClanRole.class, rs.getString("role"), ClanRole.MEMBER), rs.getLong("joined_at"), rs.getLong("last_seen"),
                Sql.nz(rs.getString("name_cache")), rs.getBoolean("online_mode"), rs.getLong("playtime_s"));
    }
}
