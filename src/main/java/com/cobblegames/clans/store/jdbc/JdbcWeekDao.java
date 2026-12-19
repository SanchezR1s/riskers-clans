package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.store.WeekDao;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Weekly tables: clan_weeks, clan_week_clan, clan_week_mission, clan_week_member, clan_progress_batches, clan_event_dedup.
 * <p>addProgress semantics (the contract the mission flusher relies on): {@code points} is the PtC delta; {@code perPersonCap} caps what ONE
 * player may contribute per mission type per week (0 or negative = uncapped); the amount actually added is {@code min(points, cap - already)}.
 * The allowed amount goes to the player's clan_week_member.points (+ points_by_type JSON) AND to clan_week_mission.progress of every slot of
 * that type plus the GRAN_META slot. A player already counted for ANOTHER clan this week is ignored (UNIQUE(week_id, uuid): lock to the first clan).
 * The read-modify-write is done under a row lock inside the caller's transaction, so concurrent flushes from two nodes cannot exceed the cap.
 */
public final class JdbcWeekDao implements WeekDao {

    // ---- weeks ---------------------------------------------------------------------------------------------------------------

    @Override
    public Optional<WeekRow> week(Tx tx, int weekId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT week_id, mission_set, status, opened_at, closed_at, sealed_at FROM clan_weeks WHERE week_id=?")) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new WeekRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6)));
            }
        }
    }

    @Override
    public void upsertWeek(Tx tx, WeekRow w) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_weeks(week_id, mission_set, status, opened_at, closed_at, sealed_at) VALUES(?,?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE mission_set=VALUES(mission_set), status=VALUES(status), opened_at=VALUES(opened_at), "
                        + "closed_at=VALUES(closed_at), sealed_at=VALUES(sealed_at)")) {
            ps.setInt(1, w.weekId());
            ps.setString(2, Sql.nz(w.missionSetJson()).isEmpty() ? "[]" : w.missionSetJson());
            ps.setString(3, Sql.nz(w.status()).isEmpty() ? "OPEN" : w.status());
            ps.setLong(4, w.openedAt());
            ps.setLong(5, w.closedAt());
            ps.setLong(6, w.sealedAt());
            ps.executeUpdate();
        }
    }

    // ---- missions ------------------------------------------------------------------------------------------------------------

    @Override
    public List<MissionRow> missions(Tx tx, long clanId, int weekId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, week_id, slot, type, target, progress, points_per_unit FROM clan_week_mission WHERE clan_id=? AND week_id=? ORDER BY slot")) {
            ps.setLong(1, clanId);
            ps.setInt(2, weekId);
            return missionList(ps);
        }
    }

    @Override
    public List<MissionRow> missionsForWeek(Tx tx, int weekId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, week_id, slot, type, target, progress, points_per_unit FROM clan_week_mission WHERE week_id=? ORDER BY clan_id, slot")) {
            ps.setInt(1, weekId);
            return missionList(ps);
        }
    }

    /** Idempotent: an existing (clan, week, slot) row is left untouched, so a retried week-open never resets progress. */
    @Override
    public void insertMissions(Tx tx, List<MissionRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_week_mission(clan_id, week_id, slot, type, target, progress, points_per_unit) VALUES(?,?,?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE slot=slot")) {
            for (MissionRow m : rows) {
                ps.setLong(1, m.clanId());
                ps.setInt(2, m.weekId());
                ps.setInt(3, m.slot());
                ps.setString(4, m.type().name());
                ps.setLong(5, m.target());
                ps.setLong(6, m.progress());
                ps.setInt(7, m.pointsPerUnit());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    // ---- member points -------------------------------------------------------------------------------------------------------

    @Override
    public List<MemberWeekRow> members(Tx tx, long clanId, int weekId) throws SQLException {
        List<MemberWeekRow> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, week_id, uuid, points, points_by_type, quota_met, eligible FROM clan_week_member WHERE clan_id=? AND week_id=? ORDER BY points DESC, uuid")) {
            ps.setLong(1, clanId);
            ps.setInt(2, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new MemberWeekRow(rs.getLong(1), rs.getInt(2), Sql.uuidOrZero(rs.getString(3)), rs.getLong(4),
                            Sql.nz(rs.getString(5)), rs.getBoolean(6), rs.getBoolean(7)));
                }
            }
        }
        return out;
    }

    /** Update-then-insert. A player already counted for another clan this week is skipped (UNIQUE(week_id, uuid)); the other clan's row is never touched. */
    @Override
    public void upsertMemberWeek(Tx tx, MemberWeekRow r) throws SQLException {
        String json = Sql.nz(r.pointsByTypeJson()).isEmpty() ? "{}" : r.pointsByTypeJson();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_week_member SET points=?, points_by_type=?, quota_met=?, eligible=? WHERE clan_id=? AND week_id=? AND uuid=?")) {
            ps.setLong(1, r.points());
            ps.setString(2, json);
            ps.setBoolean(3, r.quotaMet());
            ps.setBoolean(4, r.eligible());
            ps.setLong(5, r.clanId());
            ps.setInt(6, r.weekId());
            ps.setString(7, r.uuid().toString());
            if (ps.executeUpdate() > 0) return;
        }
        if (memberClan(tx, r.weekId(), r.uuid(), false) != null) return;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_week_member(clan_id, week_id, uuid, points, points_by_type, quota_met, eligible) VALUES(?,?,?,?,?,?,?)")) {
            ps.setLong(1, r.clanId());
            ps.setInt(2, r.weekId());
            ps.setString(3, r.uuid().toString());
            ps.setLong(4, r.points());
            ps.setString(5, json);
            ps.setBoolean(6, r.quotaMet());
            ps.setBoolean(7, r.eligible());
            ps.executeUpdate();
        } catch (SQLException e) {
            if (!Sql.isDuplicate(e)) throw e;
        }
    }

    @Override
    public void addProgress(Tx tx, long clanId, int weekId, UUID uuid, MissionType type, long points, long perPersonCap) throws SQLException {
        if (points <= 0) return;
        long currentPoints = 0L;
        JsonObject byType = new JsonObject();
        boolean exists = false;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, points, points_by_type FROM clan_week_member WHERE week_id=? AND uuid=? FOR UPDATE")) {
            ps.setInt(1, weekId);
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    if (rs.getLong(1) != clanId) return;            // locked to the first clan this week
                    exists = true;
                    currentPoints = rs.getLong(2);
                    byType = parseObject(rs.getString(3));
                }
            }
        }
        long already = byType.has(type.name()) ? safeLong(byType.get(type.name())) : 0L;
        long allowed = perPersonCap > 0 ? Math.max(0L, Math.min(points, perPersonCap - already)) : points;
        if (allowed <= 0) return;
        byType.addProperty(type.name(), already + allowed);
        String json = byType.toString();
        if (exists) {
            try (PreparedStatement ps = tx.conn().prepareStatement(
                    "UPDATE clan_week_member SET points=?, points_by_type=? WHERE clan_id=? AND week_id=? AND uuid=?")) {
                ps.setLong(1, currentPoints + allowed);
                ps.setString(2, json);
                ps.setLong(3, clanId);
                ps.setInt(4, weekId);
                ps.setString(5, uuid.toString());
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = tx.conn().prepareStatement(
                    "INSERT INTO clan_week_member(clan_id, week_id, uuid, points, points_by_type, quota_met, eligible) VALUES(?,?,?,?,?,0,0)")) {
                ps.setLong(1, clanId);
                ps.setInt(2, weekId);
                ps.setString(3, uuid.toString());
                ps.setLong(4, allowed);
                ps.setString(5, json);
                ps.executeUpdate();
            } catch (SQLException e) {
                if (Sql.isDuplicate(e)) return;                     // another clan won the race for this player: ignored
                throw e;
            }
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE clan_week_mission SET progress=progress+? WHERE clan_id=? AND week_id=? AND (type=? OR type='GRAN_META')")) {
            ps.setLong(1, allowed);
            ps.setLong(2, clanId);
            ps.setInt(3, weekId);
            ps.setString(4, type.name());
            ps.executeUpdate();
        }
    }

    // ---- clan week results ---------------------------------------------------------------------------------------------------

    @Override
    public Optional<ClanWeekRow> clanWeek(Tx tx, int weekId, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT week_id, clan_id, division, member_snapshot_n, tax_due, score, rank_pos, rival_id, result_json FROM clan_week_clan WHERE week_id=? AND clan_id=?")) {
            ps.setInt(1, weekId);
            ps.setLong(2, clanId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(mapClanWeek(rs)) : Optional.empty(); }
        }
    }

    @Override
    public List<ClanWeekRow> clanWeeks(Tx tx, int weekId) throws SQLException {
        List<ClanWeekRow> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT week_id, clan_id, division, member_snapshot_n, tax_due, score, rank_pos, rival_id, result_json FROM clan_week_clan WHERE week_id=? ORDER BY clan_id")) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(mapClanWeek(rs));
            }
        }
        return out;
    }

    /** Key of the live-XP ledger inside result_json. */
    public static final String LIVE_KEY = "liveXp";

    /** result_json of the row parsed (null when the row does not exist), read with SELECT ... FOR UPDATE on that one row. */
    private static boolean clanWeekExistsPlain(Tx tx, int weekId, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT 1 FROM clan_week_clan WHERE week_id=? AND clan_id=?")) {
            ps.setInt(1, weekId);
            ps.setLong(2, clanId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static int insertIgnoreClanWeek(Tx tx, ClanWeekRow r, String json) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT IGNORE INTO clan_week_clan(week_id, clan_id, division, member_snapshot_n, tax_due, score, rank_pos, rival_id, result_json) VALUES(?,?,?,?,?,?,?,?,?)")) {
            ps.setInt(1, r.weekId());
            ps.setLong(2, r.clanId());
            ps.setString(3, (r.division() == null ? Division.BRONZE : r.division()).name());
            ps.setInt(4, r.memberSnapshotN());
            ps.setLong(5, r.taxDue());
            ps.setDouble(6, r.score());
            ps.setInt(7, r.rankPos());
            ps.setLong(8, r.rivalId());
            ps.setString(9, json);
            return ps.executeUpdate();
        }
    }

    private static JsonObject storedResultLocked(Tx tx, int weekId, long clanId) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT result_json FROM clan_week_clan WHERE week_id=? AND clan_id=? FOR UPDATE")) {
            ps.setInt(1, weekId);
            ps.setLong(2, clanId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? parseObject(rs.getString(1)) : null; }
        }
    }

    private static void writeResult(Tx tx, int weekId, long clanId, JsonObject json) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_week_clan SET result_json=? WHERE week_id=? AND clan_id=?")) {
            ps.setString(1, json.toString());
            ps.setInt(2, weekId);
            ps.setLong(3, clanId);
            ps.executeUpdate();
        }
    }

    @Override
    public boolean setLiveXp(Tx tx, int weekId, long clanId, JsonObject ledger) throws SQLException {
        JsonObject cur = storedResultLocked(tx, weekId, clanId);
        if (cur == null) return false;
        cur.add(LIVE_KEY, ledger);
        writeResult(tx, weekId, clanId, cur);
        return true;
    }

    @Override
    public boolean mergeResultJson(Tx tx, int weekId, long clanId, JsonObject patch) throws SQLException {
        JsonObject cur = storedResultLocked(tx, weekId, clanId);
        if (cur == null) return false;
        for (Map.Entry<String, JsonElement> e : patch.entrySet()) {
            if (!LIVE_KEY.equals(e.getKey())) cur.add(e.getKey(), e.getValue());
        }
        writeResult(tx, weekId, clanId, cur);
        return true;
    }

    @Override
    public Optional<WeekRow> weekFenced(Tx tx, int weekId) throws SQLException {
        String lock = Sql.isH2(tx.conn()) ? " FOR UPDATE" : " LOCK IN SHARE MODE";
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT week_id, mission_set, status, opened_at, closed_at, sealed_at FROM clan_weeks WHERE week_id=?" + lock)) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new WeekRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6)));
            }
        }
    }

    @Override
    public Map<Long, long[]> missionFingerprints(Tx tx, int weekId) throws SQLException {
        Map<Long, long[]> out = new HashMap<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, SUM(CASE WHEN target > 0 AND progress >= target THEN 1 ELSE 0 END), SUM(progress) FROM clan_week_mission WHERE week_id=? GROUP BY clan_id")) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getLong(1), new long[] {rs.getLong(2), rs.getLong(3)});
            }
        }
        return out;
    }

    @Override
    public Map<Long, long[]> memberFingerprints(Tx tx, int weekId) throws SQLException {
        Map<Long, long[]> out = new HashMap<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id, SUM(points), COUNT(*), SUM(CASE WHEN points > 0 THEN 1 ELSE 0 END) FROM clan_week_member WHERE week_id=? GROUP BY clan_id")) {
            ps.setInt(1, weekId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getLong(1), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)});
            }
        }
        return out;
    }

    @Override
    public void upsertClanWeek(Tx tx, ClanWeekRow r) throws SQLException {
        String json = Sql.nz(r.resultJson()).isEmpty() ? "{}" : r.resultJson();
        // Absent row: a plain read + INSERT IGNORE (insert-intention locks of different keys do not conflict). A FOR UPDATE on an ABSENT key would take a
        // gap lock under REPEATABLE READ and two writers creating different missing rows in the same gap would deadlock (1213). A brand new row cannot
        // hold a ledger yet, so nothing needs protecting. Lost race (row appeared meanwhile) falls through to the locked path below.
        if (!clanWeekExistsPlain(tx, r.weekId(), r.clanId()) && insertIgnoreClanWeek(tx, r, json) > 0) return;
        JsonObject stored = storedResultLocked(tx, r.weekId(), r.clanId());
        if (stored != null) {
            // the ledger is owned by setLiveXp: whatever copy the caller read earlier is ignored, the stored value (or its absence) wins
            JsonObject in = parseObject(json);
            JsonElement keep = stored.get(LIVE_KEY);
            if (keep != null) in.add(LIVE_KEY, keep);
            else in.remove(LIVE_KEY);
            json = in.toString();
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_week_clan(week_id, clan_id, division, member_snapshot_n, tax_due, score, rank_pos, rival_id, result_json) VALUES(?,?,?,?,?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE division=VALUES(division), member_snapshot_n=VALUES(member_snapshot_n), tax_due=VALUES(tax_due), "
                        + "score=VALUES(score), rank_pos=VALUES(rank_pos), rival_id=VALUES(rival_id), result_json=VALUES(result_json)")) {
            ps.setInt(1, r.weekId());
            ps.setLong(2, r.clanId());
            ps.setString(3, (r.division() == null ? Division.BRONZE : r.division()).name());
            ps.setInt(4, r.memberSnapshotN());
            ps.setLong(5, r.taxDue());
            ps.setDouble(6, r.score());
            ps.setInt(7, r.rankPos());
            ps.setLong(8, r.rivalId());
            ps.setString(9, json);
            ps.executeUpdate();
        }
    }

    // ---- idempotency guards --------------------------------------------------------------------------------------------------

    @Override
    public boolean markBatch(Tx tx, String node, String bootId, long batchSeq, long now) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT IGNORE INTO clan_progress_batches(node, boot_id, batch_seq, ts) VALUES(?,?,?,?)")) {
            ps.setString(1, node);
            ps.setString(2, bootId);
            ps.setLong(3, batchSeq);
            ps.setLong(4, now);
            return ps.executeUpdate() > 0;      // 0 rows = already marked (no driver-side duplicate-key warning)
        }
    }

    @Override
    public boolean dedup(Tx tx, int weekId, String kind, byte[] keyHash) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT IGNORE INTO clan_event_dedup(week_id, kind, key_hash) VALUES(?,?,?)")) {
            ps.setInt(1, weekId);
            ps.setString(2, kind);
            ps.setBytes(3, keyHash);
            return ps.executeUpdate() > 0;      // 0 rows = this event was already counted
        }
    }

    // ---- helpers -------------------------------------------------------------------------------------------------------------

    /** @return the clan id that already counts {@code uuid} in {@code weekId}, or null. */
    private static Long memberClan(Tx tx, int weekId, UUID uuid, boolean lock) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT clan_id FROM clan_week_member WHERE week_id=? AND uuid=?" + (lock ? " FOR UPDATE" : ""))) {
            ps.setInt(1, weekId);
            ps.setString(2, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        }
    }

    static JsonObject parseObject(String json) {
        if (json == null || json.isBlank()) return new JsonObject();
        try {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException ex) {
            return new JsonObject();
        }
    }

    private static long safeLong(JsonElement e) {
        try { return e.getAsLong(); } catch (RuntimeException ex) { return 0L; }
    }

    private static List<MissionRow> missionList(PreparedStatement ps) throws SQLException {
        List<MissionRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                MissionType type = Sql.enumOf(MissionType.class, rs.getString(4), null);
                if (type == null) continue;                          // a type from a newer jar
                out.add(new MissionRow(rs.getLong(1), rs.getInt(2), rs.getInt(3), type, rs.getLong(5), rs.getLong(6), rs.getInt(7)));
            }
        }
        return out;
    }

    private static ClanWeekRow mapClanWeek(ResultSet rs) throws SQLException {
        return new ClanWeekRow(rs.getInt(1), rs.getLong(2), Sql.enumOf(Division.class, rs.getString(3), Division.BRONZE), rs.getInt(4),
                rs.getLong(5), rs.getDouble(6), rs.getInt(7), rs.getLong(8), Sql.nz(rs.getString(9)));
    }
}
