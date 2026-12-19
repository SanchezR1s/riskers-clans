package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanBan;
import com.cobblegames.clans.model.Cooldown;
import com.cobblegames.clans.model.CooldownKind;
import com.cobblegames.clans.model.Invite;
import com.cobblegames.clans.model.JoinRequest;
import com.cobblegames.clans.model.Notice;
import com.cobblegames.clans.store.SocialDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Invites, join requests, cooldowns, bans and notices.
 * Expiry semantics: {@code expires_at = 0} never expires for invites/requests; reads hide expired rows (so a caller never has to compare
 * against the clock). Cooldowns are active while {@code until_ts > now}. Bans are active while {@code until_ts = 0} (permanent) or
 * {@code until_ts > now}.
 */
public final class JdbcSocialDao implements SocialDao {
    private static final long NOTICE_KEEP_SECONDS = 30L * 24 * 3600;

    // ---- invites -------------------------------------------------------------------------------------------------------------

    /** @return true when a fresh invite was stored (new row, or it replaced an EXPIRED one); false when a live invite already exists (untouched). */
    @Override
    public boolean putInvite(Tx tx, Invite inv) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT INTO clan_invites(clan_id, uuid, by_uuid, expires_at) VALUES(?,?,?,?)")) {
            ps.setLong(1, inv.clanId());
            ps.setString(2, inv.uuid().toString());
            ps.setString(3, Sql.str(inv.byUuid()));
            ps.setLong(4, inv.expiresAt());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (!Sql.isDuplicate(e)) throw e;
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_invites SET by_uuid=?, expires_at=? WHERE clan_id=? AND uuid=? AND expires_at>0 AND expires_at<=?")) {
            ps.setString(1, Sql.str(inv.byUuid()));
            ps.setLong(2, inv.expiresAt());
            ps.setLong(3, inv.clanId());
            ps.setString(4, inv.uuid().toString());
            ps.setLong(5, tx.now());
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public Optional<Invite> invite(Tx tx, long clanId, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, uuid, by_uuid, expires_at FROM clan_invites WHERE clan_id=? AND uuid=? AND (expires_at=0 OR expires_at>?)")) {
            ps.setLong(1, clanId);
            ps.setString(2, uuid.toString());
            ps.setLong(3, tx.now());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(mapInvite(rs)) : Optional.empty(); }
        }
    }

    @Override
    public List<Invite> invitesFor(Tx tx, UUID uuid) throws SQLException {
        List<Invite> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, uuid, by_uuid, expires_at FROM clan_invites WHERE uuid=? AND (expires_at=0 OR expires_at>?) ORDER BY expires_at, clan_id")) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, tx.now());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(mapInvite(rs));
            }
        }
        return out;
    }

    @Override
    public int deleteInvites(Tx tx, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_invites WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate();
        }
    }

    // ---- join requests -------------------------------------------------------------------------------------------------------

    /** Same contract as {@link #putInvite}: false when a live request for the pair already exists. */
    @Override
    public boolean putRequest(Tx tx, JoinRequest r) throws SQLException {
        String msg = clip(r.message(), 96);
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT INTO clan_requests(clan_id, uuid, msg, expires_at) VALUES(?,?,?,?)")) {
            ps.setLong(1, r.clanId());
            ps.setString(2, r.uuid().toString());
            ps.setString(3, msg);
            ps.setLong(4, r.expiresAt());
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (!Sql.isDuplicate(e)) throw e;
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_requests SET msg=?, expires_at=? WHERE clan_id=? AND uuid=? AND expires_at>0 AND expires_at<=?")) {
            ps.setString(1, msg);
            ps.setLong(2, r.expiresAt());
            ps.setLong(3, r.clanId());
            ps.setString(4, r.uuid().toString());
            ps.setLong(5, tx.now());
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public List<JoinRequest> requestsFor(Tx tx, long clanId) throws SQLException {
        List<JoinRequest> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, uuid, msg, expires_at FROM clan_requests WHERE clan_id=? AND (expires_at=0 OR expires_at>?) ORDER BY expires_at, uuid")) {
            ps.setLong(1, clanId);
            ps.setLong(2, tx.now());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new JoinRequest(rs.getLong(1), Sql.uuidOrZero(rs.getString(2)), Sql.nz(rs.getString(3)), rs.getLong(4)));
                }
            }
        }
        return out;
    }

    @Override
    public boolean deleteRequest(Tx tx, long clanId, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_requests WHERE clan_id=? AND uuid=?")) {
            ps.setLong(1, clanId);
            ps.setString(2, uuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    // ---- cooldowns and bans --------------------------------------------------------------------------------------------------

    /** Upsert; the later of the old and new deadline wins, so a short cooldown never shortens a longer one. */
    @Override
    public void putCooldown(Tx tx, Cooldown c) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_cooldowns(uuid, kind, clan_id, until_ts) VALUES(?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE until_ts = GREATEST(until_ts, VALUES(until_ts))")) {
            ps.setString(1, c.uuid().toString());
            ps.setString(2, c.kind().name());
            ps.setLong(3, c.clanId());
            ps.setLong(4, c.until());
            ps.executeUpdate();
        }
    }

    @Override
    public Optional<Cooldown> cooldown(Tx tx, UUID uuid, CooldownKind kind, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT until_ts FROM clan_cooldowns WHERE uuid=? AND kind=? AND clan_id=? AND until_ts>?")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, kind.name());
            ps.setLong(3, clanId);
            ps.setLong(4, tx.now());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Cooldown(uuid, kind, clanId, rs.getLong(1))) : Optional.empty();
            }
        }
    }

    @Override
    public Optional<ClanBan> ban(Tx tx, UUID uuid, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT until_ts, reason FROM clan_bans WHERE uuid=? AND clan_id=? AND (until_ts=0 OR until_ts>?)")) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, clanId);
            ps.setLong(3, tx.now());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new ClanBan(uuid, clanId, rs.getLong(1), Sql.nz(rs.getString(2)))) : Optional.empty();
            }
        }
    }

    // ---- notices -------------------------------------------------------------------------------------------------------------

    @Override
    public long addNotice(Tx tx, Notice n) throws SQLException {
        long created = n.createdAt() > 0 ? n.createdAt() : tx.now();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_notices(clan_id, uuid, body, created_at, read_at) VALUES(?,?,?,?,0)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, n.clanId());
            ps.setString(2, n.uuid().toString());
            ps.setString(3, clip(n.text(), 256));
            ps.setLong(4, created);
            ps.executeUpdate();
            try (ResultSet k = ps.getGeneratedKeys()) { return k.next() ? k.getLong(1) : 0L; }
        }
    }

    @Override
    public List<Notice> unreadNotices(Tx tx, UUID uuid) throws SQLException {
        List<Notice> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id, clan_id, uuid, body, created_at, read_at FROM clan_notices WHERE uuid=? AND read_at=0 ORDER BY id LIMIT 50")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Notice(rs.getLong(1), rs.getLong(2), Sql.uuidOrZero(rs.getString(3)), Sql.nz(rs.getString(4)),
                            rs.getLong(5), rs.getLong(6)));
                }
            }
        }
        return out;
    }

    @Override
    public int markNoticesRead(Tx tx, UUID uuid, long now) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_notices SET read_at=? WHERE uuid=? AND read_at=0")) {
            ps.setLong(1, Math.max(1L, now));
            ps.setString(2, uuid.toString());
            return ps.executeUpdate();
        }
    }

    @Override
    public int markNoticesReadByIds(Tx tx, UUID uuid, java.util.List<Long> ids, long now) throws SQLException {
        int n = 0;
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_notices SET read_at=? WHERE uuid=? AND id=? AND read_at=0")) {
            for (Long id : ids) {
                ps.setLong(1, Math.max(1L, now));
                ps.setString(2, uuid.toString());
                ps.setLong(3, id);
                n += ps.executeUpdate();
            }
        }
        return n;
    }

    // ---- housekeeping --------------------------------------------------------------------------------------------------------

    /** Deletes expired invites, requests, cooldowns, bans and reservations, and notices read more than 30 days ago. */
    @Override
    public int purgeExpired(Tx tx, long now) throws SQLException {
        int total = 0;
        total += exec(tx, "DELETE FROM clan_invites WHERE expires_at>0 AND expires_at<=?", now);
        total += exec(tx, "DELETE FROM clan_requests WHERE expires_at>0 AND expires_at<=?", now);
        total += exec(tx, "DELETE FROM clan_cooldowns WHERE until_ts<=?", now);
        total += exec(tx, "DELETE FROM clan_bans WHERE until_ts>0 AND until_ts<=?", now);
        total += exec(tx, "DELETE FROM clan_name_reservations WHERE until_ts>0 AND until_ts<=?", now);
        total += exec(tx, "DELETE FROM clan_notices WHERE read_at>0 AND read_at<=?", now - NOTICE_KEEP_SECONDS);
        return total;
    }

    private static int exec(Tx tx, String sql, long arg) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setLong(1, arg);
            return ps.executeUpdate();
        }
    }

    private static Invite mapInvite(ResultSet rs) throws SQLException {
        return new Invite(rs.getLong(1), Sql.uuidOrZero(rs.getString(2)), Sql.uuid(rs.getString(3)), rs.getLong(4));
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
