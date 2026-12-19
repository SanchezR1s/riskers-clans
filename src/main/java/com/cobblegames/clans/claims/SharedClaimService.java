package com.cobblegames.clans.claims;

import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SharedClaim;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Opt-in sharing of one Flan claim with the owner's clan (owner rule, Round 6). Writes run on the DB thread; every future completes AFTER the
 * access index was republished (read-your-write). Reads of the index are in-memory and safe from the server thread.
 */
public interface SharedClaimService {
    /** @param changed false when the claim was already shared with this very clan (nothing written). */
    record ShareResult(SharedClaim claim, boolean changed) {}

    /** Most claims one player may share per server (guards the table, not a gameplay rule). */
    int MAX_PER_OWNER = 64;

    /**
     * The caller (command layer) has already proven with Flan that actor owns claimId. Errors: NOT_IN_CLAN, LIMIT_REACHED(claim),
     * NODE_READ_ONLY / MAINTENANCE through the usual mapping.
     */
    CompletableFuture<Result<ShareResult>> share(Actor actor, UUID claimId, String dimension, String label);

    /** Owner (or staff) stops sharing. Works even if the owner has since left the clan. Errors: NOT_FOUND(claim), NO_PERMISSION(claim_owner). */
    CompletableFuture<Result<SharedClaim>> unshare(Actor actor, UUID claimId);

    /** Reloads this server's rows, drops orphans (owner left the clan / clan disbanded) and publishes the new index. */
    CompletableFuture<Void> reload();

    SharedClaimIndex index();
}
