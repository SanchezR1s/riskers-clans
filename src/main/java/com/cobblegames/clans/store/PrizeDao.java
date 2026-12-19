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

public interface PrizeDao {
    /** INSERT IGNORE on UNIQUE(clan_id, week_id, kind, uuid). @return false when it already existed. */
    boolean enqueue(Tx tx, PrizeRow row) throws java.sql.SQLException;
    /** Claims EXACTLY ONE PENDING or DEFERRED-and-due row: state=SENDING, step=1, node, lease_until. Empty when none. */
    Optional<PrizeRow> claimOne(Tx tx, String node, long leaseUntil, long now) throws java.sql.SQLException;
    boolean setStep(Tx tx, long id, int step, long leaseUntil) throws java.sql.SQLException;
    boolean finish(Tx tx, long id, PrizeState state) throws java.sql.SQLException;
    /** Expired SENDING leases: step&lt;3 back to PENDING, step=3 to UNCERTAIN. @return rows touched. */
    int recoverExpired(Tx tx, long now) throws java.sql.SQLException;
    List<PrizeRow> forPlayer(Tx tx, UUID uuid, int limit) throws java.sql.SQLException;
    List<PrizeRow> byState(Tx tx, PrizeState state, int limit) throws java.sql.SQLException;
    int queuePosition(Tx tx, long id) throws java.sql.SQLException;
    Optional<PrizeRow> byId(Tx tx, long id) throws java.sql.SQLException;
}
