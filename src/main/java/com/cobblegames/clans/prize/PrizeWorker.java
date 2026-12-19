package com.cobblegames.clans.prize;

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
 * FULL node, survival only (config courier.enabled). Claims ONE row at a time, throttled to courier.perMinute, state machine:
 * step 1 claimed, 2 LP node granted, 3 command sent. Lease expiry with step&lt;3 returns to PENDING (and revokes the node), step=3 becomes UNCERTAIN
 * (at-most-once, never auto-resent). Boot and every 10 min: LuckPerms sweep of riskers.clans.courier.* orphans. LIMIT = DEFERRED.
 */
public interface PrizeWorker {
    void start();
    void stop();
}
