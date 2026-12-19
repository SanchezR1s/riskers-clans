package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.store.ClanDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * clans table. Every statement that changes a row also bumps clans.version and appends a clan_events row in the same transaction
 * (insertWithId, updateIfVersion, touch), so other nodes always see the change in their next poll.
 * A unique-key clash on name_key or tag_key from {@link #updateIfVersion} / {@link #insertWithId} is NOT swallowed: the SQLException
 * propagates and the surrounding transaction rolls back (services reserve names first via ReservationDao).
 */
public final class JdbcClanDao implements ClanDao {
    static final String COLS = "id,name,name_key,tag_text,tag_key,tag_spec,tag_render,state,unpaid_weeks,last_unpaid_week,tax_paid_week,debt,"
            + "level,xp,xp_applied_week,bank_dep,bank_prize,leader_uuid,leader_tier,tier_grace_until,selected_by_rank,recruiting,motto,streak,"
            + "best_streak,weekly_effect,weekly_effect_until,tag_changed_at,leader_changed_at,leader_xfer_until,dissolve_requested_at,"
            + "tax_holiday_until,tax_pause_used_at,created_at,frozen_at,disbanded_at,version";
    private static final String SELECT = "SELECT " + COLS + " FROM clans";

    /** Mutable columns in updateIfVersion (everything except id, created_at, version). */
    private static final String SET_COLS = "name=?,name_key=?,tag_text=?,tag_key=?,tag_spec=?,tag_render=?,state=?,unpaid_weeks=?,"
            + "last_unpaid_week=?,tax_paid_week=?,debt=?,level=?,xp=?,xp_applied_week=?,bank_dep=?,bank_prize=?,leader_uuid=?,leader_tier=?,"
            + "tier_grace_until=?,selected_by_rank=?,recruiting=?,motto=?,streak=?,best_streak=?,weekly_effect=?,weekly_effect_until=?,"
            + "tag_changed_at=?,leader_changed_at=?,leader_xfer_until=?,dissolve_requested_at=?,tax_holiday_until=?,tax_pause_used_at=?,"
            + "frozen_at=?,disbanded_at=?";

    @Override
    public Optional<ClanRow> byId(Tx tx, long id) throws SQLException {
        return one(tx, SELECT + " WHERE id=?", id);
    }

    @Override
    public Optional<ClanRow> lockById(Tx tx, long id) throws SQLException {
        return one(tx, SELECT + " WHERE id=? FOR UPDATE", id);
    }

    @Override
    public Optional<ClanRow> byNameKey(Tx tx, String nameKey) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE name_key=?")) {
            ps.setString(1, nameKey);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(map(rs)) : Optional.empty(); }
        }
    }

    @Override
    public List<ClanRow> allLive(Tx tx) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE state<>'DISBANDED' ORDER BY id")) {
            return list(ps);
        }
    }

    @Override
    public Map<Long, Long> versions(Tx tx) throws SQLException {
        Map<Long, Long> out = new HashMap<>();
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT id, version FROM clans WHERE state<>'DISBANDED'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.put(rs.getLong(1), rs.getLong(2));
        }
        return out;
    }

    @Override
    public List<ClanRow> byIds(Tx tx, Collection<Long> ids) throws SQLException {
        List<ClanRow> out = new ArrayList<>();
        for (List<Long> chunk : Sql.chunks(ids, Sql.IN_CHUNK)) {
            try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE id IN (" + Sql.marks(chunk.size()) + ") ORDER BY id")) {
                Sql.setLongs(ps, 1, chunk);
                out.addAll(list(ps));
            }
        }
        return out;
    }

    @Override
    public List<ClanRow> byState(Tx tx, ClanState state) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(SELECT + " WHERE state=? ORDER BY id")) {
            ps.setString(1, state.name());
            return list(ps);
        }
    }

    @Override
    public void insertWithId(Tx tx, ClanRow r) throws SQLException {
        long version = Math.max(1L, r.version());
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT INTO clans(" + COLS + ") VALUES(" + Sql.marks(37) + ")")) {
            int i = 1;
            ps.setLong(i++, r.id());
            i = bindMutable(ps, i, r);
            ps.setLong(i++, r.createdAt());
            ps.setLong(i++, r.frozenAt());
            ps.setLong(i++, r.disbandedAt());
            ps.setLong(i, version);
            ps.executeUpdate();
        }
        Events.append(tx, r.id(), EventKind.CLAN, version);
    }

    @Override
    public boolean updateIfVersion(Tx tx, ClanRow r, long expectedVersion) throws SQLException {
        int n;
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clans SET " + SET_COLS + ", version=version+1 WHERE id=? AND version=?")) {
            int i = 1;
            i = bindMutable(ps, i, r);
            ps.setLong(i++, r.frozenAt());
            ps.setLong(i++, r.disbandedAt());
            ps.setLong(i++, r.id());
            ps.setLong(i, expectedVersion);
            n = ps.executeUpdate();
        }
        if (n != 1) return false;
        Events.append(tx, r.id(), EventKind.CLAN, expectedVersion + 1);
        return true;
    }

    @Override
    public void addXp(Tx tx, long clanId, long delta) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clans SET xp=xp+?, version=version+1 WHERE id=?")) {
            ps.setLong(1, delta);
            ps.setLong(2, clanId);
            if (ps.executeUpdate() != 1) throw new SQLException("addXp: clan " + clanId + " does not exist");
        }
    }

    @Override
    public long touch(Tx tx, long clanId, EventKind kind) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clans SET version=version+1 WHERE id=?")) {
            ps.setLong(1, clanId);
            if (ps.executeUpdate() != 1) throw new SQLException("touch: clan " + clanId + " does not exist");
        }
        long v;
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT version FROM clans WHERE id=?")) {
            ps.setLong(1, clanId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("touch: clan " + clanId + " vanished");
                v = rs.getLong(1);
            }
        }
        Events.append(tx, clanId, kind, v);
        return v;
    }

    @Override
    public long allocateId(Tx tx) throws SQLException {
        long floor = 0L;
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(id), 0) FROM clans");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) floor = rs.getLong(1);
        }
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(clan_id), 0) FROM clan_name_reservations");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) floor = Math.max(floor, rs.getLong(1));
        }
        return Meta.next(tx, "clan_id_seq", floor);
    }

    /** Binds name .. tax_pause_used_at (32 columns, in table order). */
    private static int bindMutable(PreparedStatement ps, int from, ClanRow r) throws SQLException {
        int i = from;
        ps.setString(i++, r.name());
        ps.setString(i++, r.nameKey());
        ps.setString(i++, Sql.nz(r.tagText()));
        ps.setString(i++, r.tagKey());
        ps.setString(i++, Sql.nz(r.tagSpecJson()).isEmpty() ? "{}" : r.tagSpecJson());
        ps.setString(i++, Sql.nz(r.tagRenderJson()).isEmpty() ? "{}" : r.tagRenderJson());
        ps.setString(i++, r.state().name());
        ps.setInt(i++, r.unpaidWeeks());
        ps.setInt(i++, r.lastUnpaidWeek());
        ps.setInt(i++, r.taxPaidWeek());
        ps.setLong(i++, r.debt());
        ps.setInt(i++, r.level());
        ps.setLong(i++, r.xp());
        ps.setInt(i++, r.xpAppliedWeek());
        ps.setLong(i++, r.bankDep());
        ps.setLong(i++, r.bankPrize());
        ps.setString(i++, Sql.str(r.leaderUuid()));
        ps.setInt(i++, r.leaderTier());
        ps.setLong(i++, r.tierGraceUntil());
        ps.setString(i++, Sql.nz(r.selectedByRank()));
        ps.setString(i++, r.recruiting().name());
        ps.setString(i++, Sql.nz(r.motto()));
        ps.setInt(i++, r.streak());
        ps.setInt(i++, r.bestStreak());
        ps.setString(i++, Sql.nz(r.weeklyEffect()));
        ps.setLong(i++, r.weeklyEffectUntil());
        ps.setLong(i++, r.tagChangedAt());
        ps.setLong(i++, r.leaderChangedAt());
        ps.setLong(i++, r.leaderXferUntil());
        ps.setLong(i++, r.dissolveRequestedAt());
        ps.setLong(i++, r.taxHolidayUntil());
        ps.setLong(i++, r.taxPauseUsedAt());
        return i;
    }

    private Optional<ClanRow> one(Tx tx, String sql, long id) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(map(rs)) : Optional.empty(); }
        }
    }

    private static List<ClanRow> list(PreparedStatement ps) throws SQLException {
        List<ClanRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        }
        return out;
    }

    static ClanRow map(ResultSet rs) throws SQLException {
        return new ClanRow(
                rs.getLong("id"), rs.getString("name"), rs.getString("name_key"), rs.getString("tag_text"), rs.getString("tag_key"),
                rs.getString("tag_spec"), rs.getString("tag_render"),
                Sql.enumOf(ClanState.class, rs.getString("state"), ClanState.ACTIVE),
                rs.getInt("unpaid_weeks"), rs.getInt("last_unpaid_week"), rs.getInt("tax_paid_week"), rs.getLong("debt"),
                rs.getInt("level"), rs.getLong("xp"), rs.getInt("xp_applied_week"), rs.getLong("bank_dep"), rs.getLong("bank_prize"),
                Sql.uuidOrZero(rs.getString("leader_uuid")), rs.getInt("leader_tier"), rs.getLong("tier_grace_until"),
                rs.getString("selected_by_rank"),
                Sql.enumOf(Recruiting.class, rs.getString("recruiting"), Recruiting.REQUEST),
                rs.getString("motto"), rs.getInt("streak"), rs.getInt("best_streak"), rs.getString("weekly_effect"),
                rs.getLong("weekly_effect_until"), rs.getLong("tag_changed_at"), rs.getLong("leader_changed_at"),
                rs.getLong("leader_xfer_until"), rs.getLong("dissolve_requested_at"), rs.getLong("tax_holiday_until"),
                rs.getLong("tax_pause_used_at"), rs.getLong("created_at"), rs.getLong("frozen_at"), rs.getLong("disbanded_at"),
                rs.getLong("version"));
    }
}
