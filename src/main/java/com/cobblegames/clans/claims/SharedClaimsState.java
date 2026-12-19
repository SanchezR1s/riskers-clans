package com.cobblegames.clans.claims;

import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SnapshotHolder;

/**
 * The two volatile references the Flan permission listener reads on the server thread. The listener is registered at mod init, long before
 * the DB thread has booted the modules, so it cannot look services up: SharedClaimsModule publishes here when it initialises, and the
 * listener sees {@link SharedClaimIndex#EMPTY} / {@link ClanSnapshot#EMPTY} (= always PASS) until then.
 */
public final class SharedClaimsState {
    private SharedClaimsState() {}

    private static volatile SharedClaimIndex index = SharedClaimIndex.EMPTY;
    private static volatile SnapshotHolder snapshot;

    public static SharedClaimIndex index() { return index; }
    public static void publish(SharedClaimIndex next) { index = next == null ? SharedClaimIndex.EMPTY : next; }

    public static void bind(SnapshotHolder holder) { snapshot = holder; }
    public static ClanSnapshot snapshot() {
        SnapshotHolder h = snapshot;
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }

    /** Tests and runtime stop. */
    public static void reset() {
        index = SharedClaimIndex.EMPTY;
        snapshot = null;
    }
}
