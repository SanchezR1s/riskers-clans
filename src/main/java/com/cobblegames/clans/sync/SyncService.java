package com.cobblegames.clans.sync;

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
 * Keeps this node's snapshot equal to MariaDB. All methods are non-blocking; work happens on the DB thread.
 * Algorithm: design 3.3 (poll clan_events every 5 s with 30 s gap re-read, full reload on boot / reconnect gap / last &lt; min_seq,
 * 5-minute version reconcile, SETTINGS and PROGRESS events, snapshot file every 60 s).
 */
public interface SyncService {
    /** Boot: full load of clans, members, settings; publishes the first snapshot. */
    CompletableFuture<Void> fullLoad();
    /** Schedules the poll, reconcile and snapshot-file tasks on the DB thread. */
    void startPolling();
    /**
     * Read-your-write: call right after a commit. Reloads exactly these clans (rows, members, missions) on the DB thread and publishes
     * a new snapshot before the returned future completes. Passing a clan that no longer exists or is DISBANDED removes it and its players.
     */
    CompletableFuture<Void> refreshClans(Collection<Long> clanIds);
    /** True when the last poll succeeded within 3 intervals. */
    boolean inSync();
    NodeState state();
}
