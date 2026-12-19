package com.cobblegames.clans.membership;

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
 * Membership and roles (design 8.1, 8.2). Every method: one DB transaction, re-reads the ACTOR's role inside it (a stale cache must not let a
 * demoted officer act), locks the clan row FOR UPDATE for joins (COUNT &lt; slots, PK on uuid blocks a second clan), appends audit + clan_events,
 * then calls SyncService.refreshClans before completing so the caller sees its own write. Display nodes: ErrorCode.NODE_READ_ONLY.
 */
public interface ClanService {
    CompletableFuture<Result<Ack>> invite(Actor a, UUID target, String targetName);
    CompletableFuture<Result<ClanView>> acceptInvite(Actor a, String clanName);
    CompletableFuture<Result<Ack>> declineInvite(Actor a, String clanName);
    CompletableFuture<Result<Ack>> requestJoin(Actor a, String clanName, String message);
    CompletableFuture<Result<Ack>> answerRequest(Actor a, UUID applicant, boolean accept);
    CompletableFuture<Result<Ack>> leave(Actor a);
    CompletableFuture<Result<Ack>> kick(Actor a, UUID target);
    CompletableFuture<Result<Ack>> promote(Actor a, UUID target);
    CompletableFuture<Result<Ack>> demote(Actor a, UUID target);
    /** confirmed=false returns NEEDS_CONFIRMATION; 7-day per-clan cooldown (leader_xfer_until); re-resolves the tier at once (no inherited grace). */
    CompletableFuture<Result<Ack>> transferLeadership(Actor a, UUID target, boolean confirmed);
    CompletableFuture<Result<Ack>> claimLeadership(Actor a);
    /** Leader only. Schedules the disband 72 h out (dissolve_requested_at); second officer needed above dissolveBankThreshold. */
    CompletableFuture<Result<Ack>> requestDisband(Actor a, boolean confirmed);
    CompletableFuture<Result<Ack>> cancelDisband(Actor a);
    CompletableFuture<Result<Ack>> confirmDisband(Actor a);
    CompletableFuture<Result<Ack>> setMotto(Actor a, String motto);
    CompletableFuture<Result<Ack>> setRecruiting(Actor a, Recruiting r);
    CompletableFuture<Result<Ack>> adminForceMove(Actor admin, UUID target, long clanId, ClanRole role);
}
