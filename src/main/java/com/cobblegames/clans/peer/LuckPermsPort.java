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

/** LuckPerms API (compileOnly, guarded by FabricLoader.isModLoaded). All calls async; offline users are loaded through the LP user manager. */
public interface LuckPermsPort {
    boolean available();
    /** Highest paid rank group of the user in context server=survival, mapped through clan_settings.tierGroups. Empty = no rank / cracked. */
    CompletableFuture<Optional<String>> paidRankGroup(UUID user, Map<String, String> tierGroups);
    /** Same as {@link #paidRankGroup}, but an online (already loaded) user is read from LuckPerms memory instead of storage. */
    default CompletableFuture<Optional<String>> paidRankGroupLoaded(UUID user, Map<String, String> tierGroups) { return paidRankGroup(user, tierGroups); }
    /** Temporary permission node (Courier send trick, design 6.8). */
    CompletableFuture<Boolean> grantNode(UUID user, String node);
    CompletableFuture<Boolean> revokeNode(UUID user, String node);
    /** Removes every node starting with prefix from every loaded and stored user. @return nodes removed. */
    CompletableFuture<Integer> sweepNodes(String prefix);
    CompletableFuture<Boolean> visible(UUID user, String node);

    static LuckPermsPort unavailable() {
        return new LuckPermsPort() {
            @Override public boolean available() { return false; }
            @Override public CompletableFuture<Optional<String>> paidRankGroup(UUID u, Map<String, String> m) { return CompletableFuture.completedFuture(Optional.empty()); }
            @Override public CompletableFuture<Boolean> grantNode(UUID u, String n) { return CompletableFuture.completedFuture(false); }
            @Override public CompletableFuture<Boolean> revokeNode(UUID u, String n) { return CompletableFuture.completedFuture(false); }
            @Override public CompletableFuture<Integer> sweepNodes(String p) { return CompletableFuture.completedFuture(0); }
            @Override public CompletableFuture<Boolean> visible(UUID u, String n) { return CompletableFuture.completedFuture(false); }
        };
    }
}
