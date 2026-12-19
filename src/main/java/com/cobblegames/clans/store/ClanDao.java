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

/**
 * clans table. EVERY method takes a Tx and runs on the DB thread. Writes that change a clan MUST bump clans.version and append a
 * clan_events row in the same transaction (EventDao.append) - use {@link #touch} for that.
 */
public interface ClanDao {
    Optional<ClanRow> byId(Tx tx, long id) throws java.sql.SQLException;
    /** SELECT ... FOR UPDATE. Required before any read-modify-write (join, tax, spend, role change). */
    Optional<ClanRow> lockById(Tx tx, long id) throws java.sql.SQLException;
    Optional<ClanRow> byNameKey(Tx tx, String nameKey) throws java.sql.SQLException;
    /** All non-DISBANDED clans (full load). */
    List<ClanRow> allLive(Tx tx) throws java.sql.SQLException;
    /** clanId to version for every live clan (5-minute reconcile). */
    Map<Long, Long> versions(Tx tx) throws java.sql.SQLException;
    List<ClanRow> byIds(Tx tx, Collection<Long> ids) throws java.sql.SQLException;
    List<ClanRow> byState(Tx tx, ClanState state) throws java.sql.SQLException;
    /** Insert with a PRE-ASSIGNED id (clan_name_reservations) so the ledger CREATE row can reference it before charging. */
    void insertWithId(Tx tx, ClanRow row) throws java.sql.SQLException;
    /** Optimistic update of every mutable column: WHERE id=? AND version=expected; version+1. @return false on conflict (ErrorCode.CONFLICT). */
    boolean updateIfVersion(Tx tx, ClanRow row, long expectedVersion) throws java.sql.SQLException;
    /** Plain {@code xp = xp + delta, version = version + 1} (delta may be negative: revert). The caller MUST hold {@link #lockById} and call {@link #touch}. */
    void addXp(Tx tx, long clanId, long delta) throws java.sql.SQLException;
    /** Unconditional version bump + events row, for changes made by other DAOs (members, progress). */
    long touch(Tx tx, long clanId, EventKind kind) throws java.sql.SQLException;
    /** One id from a sequence-free allocator: auto-increment reserve used by reservations. */
    long allocateId(Tx tx) throws java.sql.SQLException;
}
