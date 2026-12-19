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

/** Async append to clan_audit (never on the server thread). Every /clanadmin action and every system decision goes through here. */
public interface AuditLog {
    CompletableFuture<Void> append(ActorKind kind, UUID actor, long clanId, String action, String detailJson);
    /** In an existing transaction. */
    void appendInTx(Tx tx, ActorKind kind, UUID actor, long clanId, String action, String detailJson) throws java.sql.SQLException;
}
