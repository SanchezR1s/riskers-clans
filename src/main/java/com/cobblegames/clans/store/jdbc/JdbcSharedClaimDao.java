package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.store.SharedClaimDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** clan_shared_claims over plain PreparedStatements. No caching, no commits. */
public final class JdbcSharedClaimDao implements SharedClaimDao {
    private static final String COLS = "server_id, claim_id, owner_uuid, clan_id, dimension, label, created_at";

    @Override
    public Optional<SharedClaim> find(Tx tx, String serverId, UUID claimId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_shared_claims WHERE server_id=? AND claim_id=?")) {
            ps.setString(1, serverId);
            ps.setString(2, Sql.str(claimId));
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.ofNullable(read(rs)) : Optional.empty(); }
        }
    }

    @Override
    public List<SharedClaim> byServer(Tx tx, String serverId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_shared_claims WHERE server_id=? ORDER BY created_at, claim_id")) {
            ps.setString(1, serverId);
            return readAll(ps);
        }
    }

    @Override
    public int countByOwner(Tx tx, String serverId, UUID owner) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_shared_claims WHERE server_id=? AND owner_uuid=?")) {
            ps.setString(1, serverId);
            ps.setString(2, Sql.str(owner));
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        }
    }

    @Override
    public void upsert(Tx tx, SharedClaim c) throws SQLException {
        if (update(tx, c) > 0) return;
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT INTO clan_shared_claims(" + COLS + ") VALUES(?,?,?,?,?,?,?)")) {
            ps.setString(1, c.serverId());
            ps.setString(2, Sql.str(c.claimId()));
            ps.setString(3, Sql.str(c.ownerUuid()));
            ps.setLong(4, c.clanId());
            ps.setString(5, cut(c.dimension(), 96));
            ps.setString(6, cut(c.label(), 96));
            ps.setLong(7, c.createdAt() > 0 ? c.createdAt() : tx.now());
            ps.executeUpdate();
        } catch (SQLException e) {
            // two writers raced on the same claim: the row exists now, so the update wins
            if (!Sql.isDuplicate(e) || update(tx, c) == 0) throw e;
        }
    }

    private static int update(Tx tx, SharedClaim c) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_shared_claims SET owner_uuid=?, clan_id=?, dimension=?, label=? WHERE server_id=? AND claim_id=?")) {
            ps.setString(1, Sql.str(c.ownerUuid()));
            ps.setLong(2, c.clanId());
            ps.setString(3, cut(c.dimension(), 96));
            ps.setString(4, cut(c.label(), 96));
            ps.setString(5, c.serverId());
            ps.setString(6, Sql.str(c.claimId()));
            return ps.executeUpdate();
        }
    }

    @Override
    public boolean delete(Tx tx, String serverId, UUID claimId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_shared_claims WHERE server_id=? AND claim_id=?")) {
            ps.setString(1, serverId);
            ps.setString(2, Sql.str(claimId));
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public List<SharedClaim> orphans(Tx tx, String serverId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT s.server_id, s.claim_id, s.owner_uuid, s.clan_id, s.dimension, s.label, s.created_at FROM clan_shared_claims s "
                        + "WHERE s.server_id=? AND NOT EXISTS (SELECT 1 FROM clan_members m WHERE m.uuid=s.owner_uuid AND m.clan_id=s.clan_id)")) {
            ps.setString(1, serverId);
            return readAll(ps);
        }
    }

    private static List<SharedClaim> readAll(PreparedStatement ps) throws SQLException {
        List<SharedClaim> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                SharedClaim c = read(rs);
                if (c != null) out.add(c);
            }
        }
        return out;
    }

    /** A row with an unparsable uuid is skipped (null) rather than failing the whole index build. */
    private static SharedClaim read(ResultSet rs) throws SQLException {
        UUID claim = Sql.uuid(rs.getString(2));
        UUID owner = Sql.uuid(rs.getString(3));
        if (claim == null || owner == null) return null;
        return new SharedClaim(rs.getString(1), claim, owner, rs.getLong(4), Sql.nz(rs.getString(5)), Sql.nz(rs.getString(6)), rs.getLong(7));
    }

    private static String cut(String s, int max) {
        String v = Sql.nz(s);
        return v.length() > max ? v.substring(0, max) : v;
    }
}
