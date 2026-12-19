package com.cobblegames.clans.claims;

import com.cobblegames.clans.claims.ShareAccess.PermClass;
import com.cobblegames.clans.claims.ShareAccess.Verdict;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.sync.ClanSnapshot;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pure decision of Flan claim sharing: no Flan, no Minecraft. */
class ShareAccessTest {
    private static final UUID OWNER = new UUID(0, 1), MEMBER = new UUID(0, 2), OTHER = new UUID(0, 3), CLAIM = new UUID(1, 1);
    private static final long CLAN = 7L;

    private static PlayerClanView pv(UUID u, long clan) { return new PlayerClanView(u, clan, ClanRole.MEMBER, null, 1L); }

    private static ClanSnapshot snap(PlayerClanView... views) {
        Map<UUID, PlayerClanView> m = new HashMap<>();
        for (PlayerClanView v : views) m.put(v.uuid(), v);
        return new ClanSnapshot(Map.copyOf(m), Map.of(), Map.of(), List.of(), 1L, 1L, false);
    }

    private static final SharedClaimIndex INDEX = SharedClaimIndex.of(List.of(new SharedClaim("s", CLAIM, OWNER, CLAN, "minecraft:overworld", "casa", 1L)));
    private static final ClanSnapshot IN = snap(pv(OWNER, CLAN), pv(MEMBER, CLAN), pv(OTHER, 99L));

    private static Verdict d(ClanSnapshot s, UUID p, boolean real, PermClass pc, UUID claim, UUID owner, boolean sub) {
        return ShareAccess.decide(INDEX, s, p, real, pc, claim, owner, sub);
    }

    @Test
    void memberOfTheOwnersClanIsAllowed() {
        assertEquals(Verdict.ALLOW, d(IN, MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.ALLOW, d(IN, OWNER, true, PermClass.NORMAL, CLAIM, OWNER, false));
    }

    @Test
    void nonMemberAndPlayerWithoutClanPass() {
        assertEquals(Verdict.PASS, d(IN, OTHER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.PASS, d(IN, new UUID(0, 50), true, PermClass.NORMAL, CLAIM, OWNER, false));
    }

    @Test
    void editAndGlobalAndExplicitPermissionsNeverGranted() {
        for (PermClass pc : new PermClass[] {PermClass.EDIT, PermClass.GLOBAL, PermClass.EXPLICIT}) {
            assertEquals(Verdict.PASS, d(IN, MEMBER, true, pc, CLAIM, OWNER, false), pc.name());
        }
    }

    @Test
    void fakePlayerAndNullPlayerPass() {
        assertEquals(Verdict.PASS, d(IN, MEMBER, false, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.PASS, d(IN, null, true, PermClass.NORMAL, CLAIM, OWNER, false));
    }

    @Test
    void ownerLeftTheClanDropsTheShareAtOnce() {
        assertEquals(Verdict.PASS, d(snap(pv(MEMBER, CLAN), pv(OWNER, 99L)), MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.PASS, d(snap(pv(MEMBER, CLAN)), MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
    }

    @Test
    void memberWhoLeftLosesAccess() {
        assertEquals(Verdict.PASS, d(snap(pv(OWNER, CLAN), pv(MEMBER, 99L)), MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.PASS, d(snap(pv(OWNER, CLAN)), MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
    }

    @Test
    void claimTransferredInFlanOrUnsharedOrSubclaimPasses() {
        assertEquals(Verdict.PASS, d(IN, MEMBER, true, PermClass.NORMAL, CLAIM, OTHER, false));
        assertEquals(Verdict.PASS, d(IN, MEMBER, true, PermClass.NORMAL, new UUID(9, 9), OWNER, false));
        assertEquals(Verdict.PASS, d(IN, MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, true));
        assertEquals(Verdict.PASS, d(IN, MEMBER, true, PermClass.NORMAL, null, OWNER, false));
        assertEquals(Verdict.PASS, d(IN, MEMBER, true, PermClass.NORMAL, CLAIM, null, false));
    }

    @Test
    void emptyIndexAndEmptySnapshotPass() {
        assertEquals(Verdict.PASS, ShareAccess.decide(SharedClaimIndex.EMPTY, IN, MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertEquals(Verdict.PASS, d(ClanSnapshot.EMPTY, MEMBER, true, PermClass.NORMAL, CLAIM, OWNER, false));
        assertFalse(ShareAccess.eligible(SharedClaimIndex.EMPTY, IN, MEMBER, true));
        assertTrue(ShareAccess.eligible(INDEX, IN, MEMBER, true));
    }

    @Test
    void indexListsOwnersClaimsOldestFirst() {
        UUID c2 = new UUID(1, 2);
        SharedClaimIndex ix = SharedClaimIndex.of(List.of(new SharedClaim("s", c2, OWNER, CLAN, "d", "b", 20L),
                new SharedClaim("s", CLAIM, OWNER, CLAN, "d", "a", 10L), new SharedClaim("s", new UUID(1, 3), OTHER, 99L, "d", "c", 5L)));
        assertEquals(List.of("a", "b"), ix.ownedBy(OWNER).stream().map(SharedClaim::label).toList());
    }
}
