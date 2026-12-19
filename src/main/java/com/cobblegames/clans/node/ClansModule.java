package com.cobblegames.clans.node;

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
 * One implementable unit. NodeRuntime builds the list from ModuleList, calls init() in order on the DB thread (never the server thread),
 * then start(). init() builds the module's service and registers it in the ServiceRegistry under its interface type.
 * A module that is still a scaffold stub throws UnsupportedOperationException from init(); the runtime logs it and continues.
 */
public interface ClansModule {
    String key();
    /** Which node modes load this module (e.g. prize worker is FULL only). */
    default boolean enabledFor(ClansConfig cfg) { return true; }
    void init(ModuleContext ctx, ServiceRegistry services) throws Exception;
    /** Start schedulers/subscriptions. DB thread. */
    default void start(ModuleContext ctx, ServiceRegistry services) throws Exception {}
    default void stop() {}
    /** Completes when the work queued by stop() has finished (awaited off the server thread before the DB executor is closed). */
    default java.util.concurrent.CompletableFuture<?> stopFuture() { return java.util.concurrent.CompletableFuture.completedFuture(null); }
}
