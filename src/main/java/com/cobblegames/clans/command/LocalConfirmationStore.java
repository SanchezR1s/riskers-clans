package com.cobblegames.clans.command;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** In-memory typed confirmations, 30 s TTL. Server thread only (commands run there), so no locking. */
public final class LocalConfirmationStore implements ConfirmationStore {
    private final Map<String, Long> pending = new HashMap<>();

    @Override
    public void put(UUID player, String action, String argument) {
        long now = System.currentTimeMillis();
        if (pending.size() > 256) pending.values().removeIf(t -> t < now);
        pending.put(player + "|" + action + "|" + argument, now + com.cobblegames.clans.membership.MembershipRules.liveExtra().confirmSeconds() * 1000L);
    }

    @Override
    public boolean consume(UUID player, String action, String argument) {
        Long t = pending.remove(player + "|" + action + "|" + argument);
        return t != null && t >= System.currentTimeMillis();
    }
}
