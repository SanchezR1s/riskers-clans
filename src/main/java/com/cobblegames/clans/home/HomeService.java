package com.cobblegames.clans.home;

import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.Result;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Persistence + permission of the clan base. DB thread; every future is answered off the server thread (reply through MainThread.apply). */
public interface HomeService {
    /** Reads a clan's base. Empty = none (or a corrupt row). Works on read-only (display) nodes. */
    CompletableFuture<Optional<ClanHome>> find(long clanId);

    /**
     * Stores {@code home} for the actor's clan. Errors: NOT_IN_CLAN, NO_PERMISSION("home_role") when the live homeSetRole does not allow his
     * role, NOT_FOUND? never. The Flan checks happened on the server thread before this call.
     */
    CompletableFuture<Result<ClanHome>> set(Actor actor, ClanHome home, com.cobblegames.clans.config.ClanSettings settings);

    /** Errors: NOT_IN_CLAN, NO_PERMISSION("home_role"), NOT_FOUND("home"). */
    CompletableFuture<Result<ClanHome>> clear(Actor actor, com.cobblegames.clans.config.ClanSettings settings);
}
