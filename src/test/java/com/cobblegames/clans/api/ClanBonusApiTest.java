package com.cobblegames.clans.api;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.LiveRules;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.JsonSnapshotFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClanBonusApiTest {
    private static final long NOW = 1_760_000_000L;
    private static final long OLD_JOIN = NOW - 48 * 3600L;
    private static final long FRESH_JOIN = NOW - 2 * 3600L;
    private static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID MEMBER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID OUTSIDER = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @AfterEach
    void resetRules() {
        LiveRules.reset();
    }

    private static ClanView clan(long id, ClanState state, String effect, long until) {
        return new ClanView(id, "Alpha", TagRender.EMPTY, state, 3, 0L, 10, 2, 0L, 0L,
                LEADER, "Leader", Recruiting.OPEN, "", 1, Division.SILVER, 1, 0L,
                List.of(), List.of(LEADER, MEMBER), 1L)
                .withCrown(effect, until);
    }

    private static ClanSnapshot snap(ClanView c, UUID player, long joinedAt) {
        PlayerClanView pv = new PlayerClanView(player, c.id(), ClanRole.MEMBER, TagRender.EMPTY, c.version(), joinedAt);
        return new ClanSnapshot(Map.of(player, pv), Map.of(c.id(), c), Map.of("alpha", c.id()),
                List.of(c.id()), 1L, NOW * 1000L, false);
    }

    @Test
    void goldSilverBronzeCrownsReturnConfiguredBonus() {
        assertEquals(10, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "CROWN_GOLD", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
        assertEquals(7, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "CROWN_SILVER", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
        assertEquals(5, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "CROWN_BRONZE", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
    }

    @Test
    void expiredOrMissingCrownReturnsZero() {
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "CROWN_GOLD", NOW), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "CROWN_GOLD", NOW - 1), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.ACTIVE, "", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
    }

    @Test
    void frozenOrDisbandedClanGetsNoBonus() {
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.FROZEN, "CROWN_GOLD", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(
                snap(clan(1, ClanState.DISBANDED, "CROWN_GOLD", NOW + 3600), MEMBER, OLD_JOIN),
                MEMBER, NOW, LiveRules.DEFAULT));
    }

    @Test
    void freshMemberBlockedByAntiHoppingMinHours() {
        ClanSnapshot s = snap(clan(1, ClanState.ACTIVE, "CROWN_GOLD", NOW + 3600), MEMBER, FRESH_JOIN);
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(s, MEMBER, NOW, LiveRules.DEFAULT));

        LiveRules.apply(new ClanSettings(Map.of("passXpBonusMinClanHours", "0")));
        assertEquals(10, ClanBonusApi.computePassXpBonusPct(s, MEMBER, NOW, LiveRules.get()));
    }

    @Test
    void killSwitchAndOutsiderReturnZero() {
        ClanSnapshot s = snap(clan(1, ClanState.ACTIVE, "CROWN_GOLD", NOW + 3600), MEMBER, OLD_JOIN);
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(s, OUTSIDER, NOW, LiveRules.DEFAULT));

        LiveRules.apply(new ClanSettings(Map.of("passXpBonusGold", "0")));
        assertEquals(0, ClanBonusApi.computePassXpBonusPct(s, MEMBER, NOW, LiveRules.get()));
    }

    @Test
    void snapshotFileRoundTripsCrownAndJoinedAt(@TempDir Path tmp) throws Exception {
        ClanSnapshot orig = snap(clan(7, ClanState.ACTIVE, "CROWN_SILVER", NOW + 7200), MEMBER, OLD_JOIN);
        JsonSnapshotFile file = new JsonSnapshotFile(tmp.resolve("cache-snapshot.json"));
        file.write(orig);
        var loaded = file.read();
        assertTrue(loaded.isPresent());
        ClanView c = loaded.get().clans().get(7L);
        assertEquals("CROWN_SILVER", c.weeklyEffect());
        assertEquals(NOW + 7200, c.weeklyEffectUntil());
        assertEquals(OLD_JOIN, loaded.get().players().get(MEMBER).joinedAt());
        assertEquals(7, ClanBonusApi.computePassXpBonusPct(loaded.get(), MEMBER, NOW, LiveRules.DEFAULT));
    }
}
