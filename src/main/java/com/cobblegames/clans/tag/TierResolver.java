package com.cobblegames.clans.tag;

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
 * Resolves the leader's effective tier in ONE place (design 5.3): a FULL node worker, every 10 min and when the leader joins, via LuckPermsPort
 * (offline load). Writes leader_tier, tier_grace_until, selected_by_rank and tag_render only when the result changed (version bump + TAG event).
 * Leader change = immediate re-resolution, no inherited grace; same leader's lapse = 7-day grace. Display nodes never call LuckPerms.
 */
public interface TierResolver {
    CompletableFuture<Integer> resolveAll();
    CompletableFuture<Void> resolveClan(long clanId);
    /** In the caller's transaction (leader transfer). */
    void resolveInTx(Tx tx, ClanRow lockedClan, boolean newLeader) throws java.sql.SQLException;
}
