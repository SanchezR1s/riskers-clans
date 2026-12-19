package com.cobblegames.clans.week;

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
 * Owner of the weekly cycle (design 6.1, 6.2). A scheduler tick (every 60 s on a FULL node) acquires the lease for the due week/step,
 * renews it every 30 s (TTL 120 s), runs the steps S1..S7 and catch-up after a restart that crossed Monday. Singleton by lease + fencing.
 */
public interface WeeklyService {
    void start();
    CompletableFuture<WeekStatus> status();
    CompletableFuture<WeekStatus> simulate(int weekId);
    CompletableFuture<WeekStatus> forceClose(int weekId);
    CompletableFuture<Result<Ack>> retryStep(int weekId, CloseStep step);
    CompletableFuture<Result<Ack>> reopen(int weekId);
    record WeekStatus(int weekId, String status, List<JobRow> jobs, long closeAt) {}
}
