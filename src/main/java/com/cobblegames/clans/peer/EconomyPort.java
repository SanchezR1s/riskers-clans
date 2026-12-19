package com.cobblegames.clans.peer;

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

/** Impactor by reflection on ONE RiskersClans-Economy thread (pattern: Gyms EconomyBridge). Futures complete on that thread. */
public interface EconomyPort {
    boolean available();
    CompletableFuture<EconomyResult> withdraw(UUID player, long amount);
    CompletableFuture<EconomyResult> deposit(UUID player, long amount);
    /** -1 when unknown. */
    CompletableFuture<Long> balance(UUID player);

    static EconomyPort unavailable() {
        return new EconomyPort() {
            private <T> CompletableFuture<T> no() { return CompletableFuture.failedFuture(new IllegalStateException("economy unavailable")); }
            @Override public boolean available() { return false; }
            @Override public CompletableFuture<EconomyResult> withdraw(UUID p, long a) { return no(); }
            @Override public CompletableFuture<EconomyResult> deposit(UUID p, long a) { return no(); }
            @Override public CompletableFuture<Long> balance(UUID p) { return no(); }
        };
    }
}
