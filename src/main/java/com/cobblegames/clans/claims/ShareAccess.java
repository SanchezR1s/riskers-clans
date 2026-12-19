package com.cobblegames.clans.claims;

import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.sync.ClanSnapshot;

import java.util.UUID;

/**
 * The whole access decision of Flan claim sharing, free of any Flan or Minecraft type so it is unit-tested directly. The Flan listener only
 * classifies the permission and resolves the claim, then asks {@link #decide}. O(1): a few HashMap hits, no allocation, no I/O.
 *
 * ALLOW only when ALL hold: a real player (fake players PASS), the permission is an ordinary one ({@link PermClass#NORMAL}), the claim is a
 * TOP-LEVEL claim (subclaims keep Flan's own rules), it is shared, the player is a member of the clan it was shared with (any role, any clan
 * state except disbanded, so FROZEN keeps access), the sharer is STILL the Flan owner of the claim, and the sharer is STILL a member of that
 * clan (the owner leaving drops the share at once). Everything else PASSes, which hands the decision back to Flan.
 */
public final class ShareAccess {
    private ShareAccess() {}

    public enum Verdict { PASS, ALLOW }

    /** How the Flan side classified the permission being checked. Only NORMAL can be granted by a share. */
    public enum PermClass {
        NORMAL,
        /** flan:edit_claim / flan:edit_perms: sharing never grants editing. */
        EDIT,
        /** Flan global permissions (PvP, flight, mob spawning...) and permissions the server config fixes globally: the claim keeps governing them. */
        GLOBAL,
        /** Permissions Flan requires to be set explicitly (the owner does not even bypass them). */
        EXPLICIT
    }

    /** Cheap pre-check before any Flan lookup: is this player a member of some clan at all, and is there anything shared? */
    public static boolean eligible(SharedClaimIndex index, ClanSnapshot snapshot, UUID player, boolean realPlayer) {
        if (!realPlayer || player == null || index.isEmpty()) return false;
        return snapshot.players().get(player) != null;
    }

    public static Verdict decide(SharedClaimIndex index, ClanSnapshot snapshot, UUID player, boolean realPlayer, PermClass permClass,
                                 UUID claimId, UUID claimOwner, boolean subclaim) {
        if (permClass != PermClass.NORMAL || subclaim || claimId == null || claimOwner == null) return Verdict.PASS;
        if (!eligible(index, snapshot, player, realPlayer)) return Verdict.PASS;
        SharedClaim share = index.get(claimId);
        if (share == null || !share.ownerUuid().equals(claimOwner)) return Verdict.PASS;
        PlayerClanView mine = snapshot.players().get(player);
        if (mine == null || mine.clanId() != share.clanId()) return Verdict.PASS;
        PlayerClanView owner = snapshot.players().get(share.ownerUuid());
        if (owner == null || owner.clanId() != share.clanId()) return Verdict.PASS;
        return Verdict.ALLOW;
    }
}
