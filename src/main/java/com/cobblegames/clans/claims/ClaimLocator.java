package com.cobblegames.clans.claims;

import net.minecraft.server.network.ServerPlayerEntity;

import java.util.UUID;

/**
 * Finds the Flan claim a player is standing in. Server thread only (Flan's claim storage is in memory, no I/O). The Flan implementation is
 * only loaded when Flan is present; nodes without it have no ClaimLocator registered and the claim commands answer "Flan no esta disponible".
 */
public interface ClaimLocator {
    Located locate(ServerPlayerEntity player);

    /**
     * Server thread. Looks a TOP-LEVEL claim up by id in one dimension (clan base check). {@code exists} false = the dimension or the claim is
     * gone; {@code owner} null = an admin claim; {@code contains} = the block position is still inside the claim box.
     */
    default Found find(net.minecraft.server.MinecraftServer server, String dimension, UUID claimId, int x, int y, int z) { return Found.UNKNOWN; }

    record Found(boolean known, boolean exists, UUID owner, boolean contains) {
        public static final Found UNKNOWN = new Found(false, false, null, false);
    }

    enum Kind { NONE, ADMIN, PLAYER }

    /**
     * claimId/owner are those of the TOP-LEVEL claim (a subclaim resolves to its parent, viaSubclaim says it happened).
     * name is Flan's claim name, possibly empty.
     */
    record Located(Kind kind, UUID claimId, UUID owner, String dimension, String name, boolean viaSubclaim) {
        public static final Located NONE = new Located(Kind.NONE, null, null, "", "", false);
    }
}
