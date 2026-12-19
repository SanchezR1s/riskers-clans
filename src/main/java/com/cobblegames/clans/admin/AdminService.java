package com.cobblegames.clans.admin;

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

/** Staff operations behind /clanadmin that are not owned by another module: freeze/unfreeze, state changes, restore, settings, kill-switch, node list, pending queues. */
public interface AdminService {
    CompletableFuture<Result<Ack>> setState(Actor admin, long clanId, ClanState state, String reason);
    CompletableFuture<Result<Ack>> setSetting(Actor admin, String key, String value);
    CompletableFuture<Result<Ack>> killSwitch(Actor admin, boolean frozenAll);
    CompletableFuture<List<NodeRow>> nodes();
    CompletableFuture<List<LedgerEntry>> pendingLedger(int limit);
    CompletableFuture<Result<Ack>> migrateUuid(Actor admin, UUID oldUuid, UUID newUuid);
    CompletableFuture<List<String>> reloadConfig();
    /** C12: /clanadmin recargar todos: writes the cluster reload token; every node reloads at its next heartbeat. FULL nodes only (needs a write). */
    CompletableFuture<Result<Ack>> reloadAll(Actor admin);
    /** F2: keys the jar ships but the owner's files lack (never auto-merged). Runs on the DB executor. */
    CompletableFuture<List<String>> catalogDiff();
    /** C2i: preview of a message key (raw + rendered with sample values). Runs on the DB executor. */
    CompletableFuture<List<String>> messagePreview(String key);
    /** C2i: jar keys missing from the active catalogue and keys whose placeholders drifted. Runs on the DB executor. */
    CompletableFuture<List<String>> messagesMissing();
}
