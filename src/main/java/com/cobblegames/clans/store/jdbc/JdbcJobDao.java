package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.JobRow;
import com.cobblegames.clans.store.JobDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * clan_jobs: one lease row per (week, step) with a fencing epoch (design 6.2).
 * State strings used here: PENDING (fresh), RUNNING (leased), DONE (finished: never acquired again). Any other string passed to
 * {@link #finish} (for example FAILED) leaves the job acquirable again once its lease has lapsed.
 */
public final class JdbcJobDao implements JobDao {
    static final String DONE = "DONE";

    @Override
    public Optional<Long> acquire(Tx tx, int weekId, int step, String node, long now, long ttlSeconds) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_jobs(week_id, step, owner_node, owner_epoch, lease_until, state) VALUES(?,?,'',0,0,'PENDING') "
                        + "ON DUPLICATE KEY UPDATE week_id=week_id")) {
            ps.setInt(1, weekId);
            ps.setInt(2, step);
            ps.executeUpdate();
        }
        String owner;
        long epoch;
        long lease;
        String state;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT owner_node, owner_epoch, lease_until, state FROM clan_jobs WHERE week_id=? AND step=? FOR UPDATE")) {
            ps.setInt(1, weekId);
            ps.setInt(2, step);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                owner = rs.getString(1);
                epoch = rs.getLong(2);
                lease = rs.getLong(3);
                state = rs.getString(4);
            }
        }
        if (DONE.equals(state)) return Optional.empty();
        boolean leaseLive = lease > now && owner != null && !owner.isEmpty();
        if (leaseLive && !owner.equals(node)) return Optional.empty();
        long next = epoch + 1;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_jobs SET owner_node=?, owner_epoch=?, lease_until=?, state='RUNNING' WHERE week_id=? AND step=? AND owner_epoch=?")) {
            ps.setString(1, node);
            ps.setLong(2, next);
            ps.setLong(3, now + Math.max(1L, ttlSeconds));
            ps.setInt(4, weekId);
            ps.setInt(5, step);
            ps.setLong(6, epoch);
            if (ps.executeUpdate() != 1) return Optional.empty();
        }
        return Optional.of(next);
    }

    @Override
    public boolean renew(Tx tx, int weekId, int step, long epoch, long now, long ttlSeconds) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_jobs SET lease_until=? WHERE week_id=? AND step=? AND owner_epoch=? AND state='RUNNING'")) {
            ps.setLong(1, now + Math.max(1L, ttlSeconds));
            ps.setInt(2, weekId);
            ps.setInt(3, step);
            ps.setLong(4, epoch);
            return ps.executeUpdate() == 1;
        }
    }

    @Override
    public boolean holdsEpoch(Tx tx, int weekId, int step, long epoch) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT owner_epoch FROM clan_jobs WHERE week_id=? AND step=? FOR UPDATE")) {
            ps.setInt(1, weekId);
            ps.setInt(2, step);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getLong(1) == epoch; }
        }
    }

    /** Fenced: a node that lost the lease (epoch moved on) changes nothing. */
    @Override
    public void finish(Tx tx, int weekId, int step, long epoch, String state) throws SQLException {
        boolean done = DONE.equals(state);
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_jobs SET state=?" + (done ? ", lease_until=0" : "") + " WHERE week_id=? AND step=? AND owner_epoch=?")) {
            ps.setString(1, state);
            ps.setInt(2, weekId);
            ps.setInt(3, step);
            ps.setLong(4, epoch);
            ps.executeUpdate();
        }
    }

    @Override
    public List<JobRow> forWeek(Tx tx, int weekId) throws SQLException {
        List<JobRow> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT week_id, step, owner_node, owner_epoch, lease_until, state FROM clan_jobs WHERE week_id=? ORDER BY step")) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new JobRow(rs.getInt(1), rs.getInt(2), Sql.nz(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getString(6)));
            }
        }
        return out;
    }
}
