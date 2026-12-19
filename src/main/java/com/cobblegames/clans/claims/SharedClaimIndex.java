package com.cobblegames.clans.claims;

import com.cobblegames.clans.model.SharedClaim;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable view of this server's shared claims, keyed by Flan's claim UUID (unique across dimensions, so the dimension is not part of the key).
 * Built on the DB thread, published through {@link SharedClaimsState}, read on the server thread: get() is one HashMap hit, no allocation.
 */
public final class SharedClaimIndex {
    public static final SharedClaimIndex EMPTY = new SharedClaimIndex(Map.of());

    private final Map<UUID, SharedClaim> byClaim;

    private SharedClaimIndex(Map<UUID, SharedClaim> byClaim) { this.byClaim = byClaim; }

    public static SharedClaimIndex of(Collection<SharedClaim> rows) {
        if (rows == null || rows.isEmpty()) return EMPTY;
        Map<UUID, SharedClaim> m = new HashMap<>();
        for (SharedClaim c : rows) m.put(c.claimId(), c);
        return new SharedClaimIndex(Map.copyOf(m));
    }

    public SharedClaim get(UUID claimId) { return byClaim.get(claimId); }

    public boolean isEmpty() { return byClaim.isEmpty(); }

    public int size() { return byClaim.size(); }

    /** For /clan claim lista (not a hot path): the shares owned by one player, oldest first. */
    public List<SharedClaim> ownedBy(UUID owner) {
        List<SharedClaim> out = new ArrayList<>();
        for (SharedClaim c : byClaim.values()) if (c.ownerUuid().equals(owner)) out.add(c);
        out.sort(Comparator.comparingLong(SharedClaim::createdAt).thenComparing(c -> c.claimId().toString()));
        return out;
    }
}
