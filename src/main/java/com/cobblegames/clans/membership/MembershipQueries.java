package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-side companion of {@link ClanService} for the commands (they may not touch JDBC): lists that the snapshot does not carry.
 * One async read each on the DB thread, never on the server thread; allowed on DISPLAY nodes too (read-only). Registered by MembershipModule.
 */
public interface MembershipQueries {
    /** Pending, unexpired invitations of a player. secondsLeft is computed in DB time. */
    record InviteInfo(long clanId, String clanName, long secondsLeft) {}

    /** A pending join request, with the applicant's cached name. */
    record RequestInfo(UUID uuid, String name, String message, long secondsLeft) {}

    CompletableFuture<List<InviteInfo>> invitesOf(UUID player);

    /** Requests of the officer's own clan. Err NOT_IN_CLAN / NO_PERMISSION otherwise. */
    CompletableFuture<Result<List<RequestInfo>>> requestsOf(UUID officer);

    /** Staff lookup across every clan by cached name (case-insensitive). One table read; /clanadmin only. */
    CompletableFuture<java.util.Optional<MemberRow>> findMemberByName(String name);

    /** Full roster with roles, cached names and last_seen (names are not in the snapshot). */
    CompletableFuture<List<MemberRow>> members(long clanId);
}
