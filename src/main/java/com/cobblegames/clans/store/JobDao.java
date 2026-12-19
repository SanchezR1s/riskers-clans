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

public interface JobDao {
    /** Takes the (week, step) lease when absent or expired; epoch+1. @return the new epoch, or empty when another node holds it. */
    Optional<Long> acquire(Tx tx, int weekId, int step, String node, long now, long ttlSeconds) throws java.sql.SQLException;
    /** @return false when the epoch no longer matches (we lost the lease: stop immediately). */
    boolean renew(Tx tx, int weekId, int step, long epoch, long now, long ttlSeconds) throws java.sql.SQLException;
    /** SELECT ... FOR UPDATE on the job row. Every closing transaction calls this first and aborts when it returns false. */
    boolean holdsEpoch(Tx tx, int weekId, int step, long epoch) throws java.sql.SQLException;
    void finish(Tx tx, int weekId, int step, long epoch, String state) throws java.sql.SQLException;
    List<JobRow> forWeek(Tx tx, int weekId) throws java.sql.SQLException;
}
