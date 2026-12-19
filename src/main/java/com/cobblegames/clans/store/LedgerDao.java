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

public interface LedgerDao {
    /** @return false when op_id or idem_key already exists (the idempotency guard: callers roll back on false when the entry carries money). */
    boolean insert(Tx tx, LedgerEntry e) throws java.sql.SQLException;
    Optional<LedgerEntry> byOpId(Tx tx, String opId) throws java.sql.SQLException;
    Optional<LedgerEntry> byIdem(Tx tx, String idemKey) throws java.sql.SQLException;
    /** UPDATE ... SET state=? WHERE op_id=? AND state=expected. @return true iff exactly one row changed. */
    boolean transition(Tx tx, String opId, LedgerState expected, LedgerState next, String auditFlag) throws java.sql.SQLException;
    boolean setStep(Tx tx, String opId, int step) throws java.sql.SQLException;
    /** PENDING rows of this node older than ageSeconds (recovery). */
    List<LedgerEntry> pendingForNode(Tx tx, String node, long olderThanTs) throws java.sql.SQLException;
    /** PENDING rows older than the cutoff owned by ANOTHER node that has not sent a heartbeat since {@code aliveSinceTs} (crashed or retired node). */
    List<LedgerEntry> pendingOrphans(Tx tx, String exceptNode, long olderThanTs, long aliveSinceTs) throws java.sql.SQLException;
    /** Atomic claim of an orphan row: true when this node now owns it. */
    boolean adopt(Tx tx, String opId, String fromNode, String toNode) throws java.sql.SQLException;
    List<LedgerEntry> needsReview(Tx tx, int limit) throws java.sql.SQLException;
    /** Sum of PENDING+APPLIED DEPOSIT amounts for the player since dayStart, locked (FOR UPDATE) for the daily cap. */
    long depositedSince(Tx tx, UUID uuid, long dayStartTs) throws java.sql.SQLException;
    List<LedgerEntry> byClan(Tx tx, long clanId, int limit) throws java.sql.SQLException;
    /** Sum of APPLIED rows of one kind stamped with this actor whose idem_key starts with the prefix, since the timestamp (clan shop daily cap, 0.1.8). */
    long spentSince(Tx tx, UUID uuid, LedgerKind kind, String idemPrefix, long sinceTs) throws java.sql.SQLException;
    /** Same sum for a whole clan, whoever bought (clan shop weekly cap, 0.1.8). */
    long clanSpentSince(Tx tx, long clanId, LedgerKind kind, String idemPrefix, long sinceTs) throws java.sql.SQLException;
}
