package com.cobblegames.clans.store;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import com.cobblegames.clans.model.*;
import com.cobblegames.clans.db.*;
import com.cobblegames.clans.config.*;
import com.cobblegames.clans.store.*;
import com.cobblegames.clans.sync.*;
import com.cobblegames.clans.node.*;
import com.cobblegames.clans.peer.*;
import com.cobblegames.clans.util.*;
import java.util.concurrent.atomic.*;
import com.cobblegames.clans.mission.*;
import com.cobblegames.clans.tag.*;
import com.cobblegames.clans.membership.*;
import com.cobblegames.clans.tax.*;
import com.cobblegames.clans.bank.*;
import com.cobblegames.clans.week.*;
import com.cobblegames.clans.prize.*;
import com.cobblegames.clans.display.*;
import com.cobblegames.clans.command.*;
import com.cobblegames.clans.admin.*;

/** clan_weeks, clan_week_clan, clan_week_mission, clan_week_member, clan_progress_batches, clan_event_dedup. */
public interface WeekDao {
    Optional<WeekRow> week(Tx tx, int weekId) throws java.sql.SQLException;
    void upsertWeek(Tx tx, WeekRow w) throws java.sql.SQLException;
    List<MissionRow> missions(Tx tx, long clanId, int weekId) throws java.sql.SQLException;
    List<MissionRow> missionsForWeek(Tx tx, int weekId) throws java.sql.SQLException;
    void insertMissions(Tx tx, List<MissionRow> rows) throws java.sql.SQLException;
    List<MemberWeekRow> members(Tx tx, long clanId, int weekId) throws java.sql.SQLException;
    Optional<ClanWeekRow> clanWeek(Tx tx, int weekId, long clanId) throws java.sql.SQLException;
    List<ClanWeekRow> clanWeeks(Tx tx, int weekId) throws java.sql.SQLException;
    /**
     * Writes a clan-week row. 0.1.6: the live-XP ledger (result_json.liveXp) is NEVER taken from {@code r}; the value already stored (read under a row lock in the
     * same statement sequence) is kept, so a writer holding a stale copy of the row cannot erase or roll back credit that was already paid.
     */
    void upsertClanWeek(Tx tx, ClanWeekRow r) throws java.sql.SQLException;
    /** Replaces ONLY result_json.liveXp of an existing clan-week row (row-locked read-merge-write). @return false when the row does not exist. */
    boolean setLiveXp(Tx tx, int weekId, long clanId, com.google.gson.JsonObject ledger) throws java.sql.SQLException;
    /** Merges the top-level keys of {@code patch} into result_json of an existing row (row-locked read-merge-write; liveXp is never touched). @return false when absent. */
    boolean mergeResultJson(Tx tx, int weekId, long clanId, com.google.gson.JsonObject patch) throws java.sql.SQLException;
    /**
     * Week row read with a lock that makes the S1 seal ({@link #upsertWeek} to SEALED) wait until this transaction ends (shared lock on MariaDB,
     * exclusive row lock on H2 which has no shared mode). Empty when the week does not exist.
     */
    Optional<WeekRow> weekFenced(Tx tx, int weekId) throws java.sql.SQLException;
    /** Sweep fingerprint 1: clanId -> {completed missions, sum of progress} of the week. */
    Map<Long, long[]> missionFingerprints(Tx tx, int weekId) throws java.sql.SQLException;
    /** Sweep fingerprint 2: clanId -> {sum of member points, member rows, member rows with points > 0} of the week. */
    Map<Long, long[]> memberFingerprints(Tx tx, int weekId) throws java.sql.SQLException;
    void upsertMemberWeek(Tx tx, MemberWeekRow r) throws java.sql.SQLException;
    /** Insert (node,boot_id,batch_seq) in the SAME tx as the progress upserts. @return false when the batch was already applied (retry after ambiguous commit). */
    boolean markBatch(Tx tx, String node, String bootId, long batchSeq, long now) throws java.sql.SQLException;
    /** INSERT IGNORE into clan_event_dedup. @return true when the key was new (the event may count). */
    boolean dedup(Tx tx, int weekId, String kind, byte[] keyHash) throws java.sql.SQLException;
    /** Atomic add on clan_week_mission.progress and clan_week_member.points with the per-person cap applied in SQL (LEAST). */
    void addProgress(Tx tx, long clanId, int weekId, UUID uuid, MissionType type, long points, long perPersonCap) throws java.sql.SQLException;
}
