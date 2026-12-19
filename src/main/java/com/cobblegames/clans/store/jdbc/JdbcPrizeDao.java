package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.PrizeRow;
import com.cobblegames.clans.model.PrizeState;
import com.cobblegames.clans.store.PrizeDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * clan_prizes. Step meaning (design 6.8): 0 free, 1 claimed, 2 LP node granted, 3 command sent.
 * DEFERRED rows use lease_until as the "due again at" timestamp: claimOne picks them once lease_until has passed, and finish(DEFERRED)
 * leaves lease_until as the caller set it with setStep (so set the retry time first, then finish).
 */
public final class JdbcPrizeDao implements PrizeDao {
    private static final String COLS = "id, clan_id, week_id, uuid, kind, payload, state, step, node, lease_until";

    /** INSERT guarded by UNIQUE(clan_id, week_id, kind, uuid). @return false when the prize already existed. */
    @Override
    public boolean enqueue(Tx tx, PrizeRow r) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_prizes(clan_id, week_id, uuid, kind, payload, state, step, node, lease_until) VALUES(?,?,?,?,?,?,?,?,?)")) {
            ps.setLong(1, r.clanId());
            ps.setInt(2, r.weekId());
            ps.setString(3, Sql.str(r.uuid()));
            ps.setString(4, r.kind());
            ps.setString(5, Sql.nz(r.payloadJson()).isEmpty() ? "{}" : r.payloadJson());
            ps.setString(6, r.state() == null ? PrizeState.PENDING.name() : r.state().name());
            ps.setInt(7, r.step());
            ps.setString(8, Sql.nz(r.node()));
            ps.setLong(9, r.leaseUntil());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (Sql.isDuplicate(e)) return false;
            throw e;
        }
    }

    @Override
    public Optional<PrizeRow> claimOne(Tx tx, String node, long leaseUntil, long now) throws SQLException {
        long id;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id FROM clan_prizes WHERE state='PENDING' OR (state='DEFERRED' AND lease_until<=?) ORDER BY id LIMIT 1 FOR UPDATE")) {
            ps.setLong(1, now);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                id = rs.getLong(1);
            }
        }
        int n;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_prizes SET state='SENDING', step=1, node=?, lease_until=? WHERE id=? AND (state='PENDING' OR (state='DEFERRED' AND lease_until<=?))")) {
            ps.setString(1, node);
            ps.setLong(2, leaseUntil);
            ps.setLong(3, id);
            ps.setLong(4, now);
            n = ps.executeUpdate();
        }
        return n == 1 ? byId(tx, id) : Optional.empty();
    }

    @Override
    public boolean setStep(Tx tx, long id, int step, long leaseUntil) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_prizes SET step=?, lease_until=? WHERE id=? AND state='SENDING' AND node=?")) {
            // Fenced: only the node that holds the SENDING claim can advance the row (a lease taken over by another node changes nothing).
            ps.setInt(1, step);
            ps.setLong(2, leaseUntil);
            ps.setLong(3, id);
            ps.setString(4, tx.node());
            return ps.executeUpdate() == 1;
        }
    }

    /** Terminal states (SENT, FAILED, UNCERTAIN, HELD) clear the lease; DEFERRED and PENDING keep whatever setStep stored. */
    @Override
    public boolean finish(Tx tx, long id, PrizeState state) throws SQLException {
        boolean clearLease = state == PrizeState.SENT || state == PrizeState.FAILED || state == PrizeState.UNCERTAIN || state == PrizeState.HELD;
        String sql = "UPDATE clan_prizes SET state=?" + (clearLease ? ", lease_until=0" : "") + (state == PrizeState.PENDING ? ", step=0, node=''" : "") + " WHERE id=? AND state='SENDING' AND node=?";
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setString(1, state.name());
            ps.setLong(2, id);
            ps.setString(3, tx.node());
            return ps.executeUpdate() == 1;
        }
    }

    @Override
    public int recoverExpired(Tx tx, long now) throws SQLException {
        int total;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_prizes SET state='PENDING', step=0, node='', lease_until=0 WHERE state='SENDING' AND lease_until<=? AND step<3")) {
            ps.setLong(1, now);
            total = ps.executeUpdate();
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_prizes SET state='UNCERTAIN', lease_until=0 WHERE state='SENDING' AND lease_until<=? AND step>=3")) {
            ps.setLong(1, now);
            total += ps.executeUpdate();
        }
        return total;
    }

    @Override
    public List<PrizeRow> forPlayer(Tx tx, UUID uuid, int limit) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_prizes WHERE uuid=? ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, Math.max(1, limit));
            return list(ps);
        }
    }

    @Override
    public List<PrizeRow> byState(Tx tx, PrizeState state, int limit) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_prizes WHERE state=? ORDER BY id LIMIT ?")) {
            ps.setString(1, state.name());
            ps.setInt(2, Math.max(1, limit));
            return list(ps);
        }
    }

    /** 1-based place in the queue of waiting prizes (PENDING or DEFERRED, oldest first); 0 when the row is not waiting. */
    @Override
    public int queuePosition(Tx tx, long id) throws SQLException {
        Optional<PrizeRow> row = byId(tx, id);
        if (row.isEmpty()) return 0;
        PrizeState s = row.get().state();
        if (s != PrizeState.PENDING && s != PrizeState.DEFERRED) return 0;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT COUNT(*) FROM clan_prizes WHERE (state='PENDING' OR state='DEFERRED') AND id<=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        }
    }

    @Override
    public Optional<PrizeRow> byId(Tx tx, long id) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_prizes WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(map(rs)) : Optional.empty(); }
        }
    }

    private static List<PrizeRow> list(PreparedStatement ps) throws SQLException {
        List<PrizeRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        }
        return out;
    }

    private static PrizeRow map(ResultSet rs) throws SQLException {
        return new PrizeRow(rs.getLong("id"), rs.getLong("clan_id"), rs.getInt("week_id"), Sql.uuid(rs.getString("uuid")),
                rs.getString("kind"), rs.getString("payload"), Sql.enumOf(PrizeState.class, rs.getString("state"), PrizeState.HELD),
                rs.getInt("step"), Sql.nz(rs.getString("node")), rs.getLong("lease_until"));
    }
}
