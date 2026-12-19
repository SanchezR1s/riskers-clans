package com.cobblegames.clans.shop;

import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.Result;

import java.util.concurrent.CompletableFuture;

/**
 * Clan block shop (0.1.8, owner 11-14): the leader and officers spend the clan bank on building blocks. The bank stays a sink: money never
 * reaches a wallet, it only turns into blocks at the server shop's price. Charge first (one transaction), then the command layer hands the
 * items over on the server thread; if the buyer is gone by then the charge is refunded.
 */
public interface ShopService {
    /** What was charged. fromDep + fromPrize = cost. */
    record Receipt(String opId, long clanId, String item, String name, int units, long cost, long fromDep, long fromPrize, long bankAfter) {}

    /** Price of a purchase right now, without buying. Err NOT_FOUND = not in the catalogue. */
    Result<Long> quote(String item, int units);

    CompletableFuture<Result<Receipt>> buy(Actor actor, String item, int units);

    /** Puts a charge back (delivery impossible). Idempotent per receipt. */
    CompletableFuture<Result<Long>> refund(Receipt receipt, String reason);
}
