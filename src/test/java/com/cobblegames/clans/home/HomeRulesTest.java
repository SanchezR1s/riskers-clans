package com.cobblegames.clans.home;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.SettingSpecs;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.SettingKeys;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HomeRulesTest {
    private static ClanSettings with(String k, String v) { return new ClanSettings(Map.of(k, v)); }

    @Test
    void defaultsAreSafe() {
        ClanSettings d = ClanSettings.defaults();
        assertTrue(HomeRules.enabled(d));
        assertTrue(HomeRules.canSet(d, ClanRole.LEADER));
        assertFalse(HomeRules.canSet(d, ClanRole.OFFICER));
        assertFalse(HomeRules.canSet(d, ClanRole.MEMBER));
        assertEquals(5, HomeRules.warmupSeconds(d));
        assertEquals(300, HomeRules.cooldownSeconds(d));
        assertEquals(0.5, HomeRules.moveTolerance(d), 1e-9);
        assertTrue(HomeRules.blockedDimensions(d).contains("dawndungeons:expeditions"));
    }

    @Test
    void officersCanBeAllowedLive() {
        ClanSettings s = with(HomeRules.SET_ROLE, "2");
        assertTrue(HomeRules.canSet(s, ClanRole.OFFICER));
        assertFalse(HomeRules.canSet(s, ClanRole.MEMBER));
    }

    @Test
    void blockedDimensionsMergeOwnAndGuardList() {
        Set<String> own = HomeRules.parseDims(" Minigame:Minigame , ,x:y");
        assertEquals(Set.of("minigame:minigame", "x:y"), own);
        assertTrue(HomeRules.blocked("minigame:minigame", own, Set.of()));
        assertTrue(HomeRules.blocked("a:b", own, Set.of("a:b")));
        assertFalse(HomeRules.blocked("minecraft:overworld", own, Set.of("a:b")));
        assertTrue(HomeRules.blocked(null, own, Set.of()));
    }

    @Test
    void claimValidity() {
        UUID owner = new UUID(1, 1), other = new UUID(2, 2);
        assertTrue(HomeRules.claimValid(true, owner, owner, ClanRole.LEADER, false));
        assertTrue(HomeRules.claimValid(true, owner, owner, ClanRole.OFFICER, false));
        assertFalse(HomeRules.claimValid(false, owner, owner, ClanRole.LEADER, false), "claim deleted");
        assertFalse(HomeRules.claimValid(true, other, owner, ClanRole.LEADER, false), "owner changed");
        assertFalse(HomeRules.claimValid(true, null, owner, ClanRole.LEADER, false), "became an admin claim");
        assertFalse(HomeRules.claimValid(true, owner, owner, null, true), "owner left the clan");
        assertFalse(HomeRules.claimValid(true, owner, owner, ClanRole.MEMBER, false), "member claim no longer shared");
        assertTrue(HomeRules.claimValid(true, owner, owner, ClanRole.MEMBER, true), "member claim shared with the clan");
    }

    @Test
    void settingSpecsAcceptTheDefaultsAndRejectBadValues() {
        for (String k : new String[] {SettingKeys.HOME_ENABLED, SettingKeys.HOME_SET_ROLE, SettingKeys.HOME_WARMUP, SettingKeys.HOME_COOLDOWN,
                SettingKeys.HOME_MOVE_TENTHS, SettingKeys.HOME_BLOCKED_DIMS, SettingKeys.HOME_USE_GUARD}) {
            assertTrue(SettingSpecs.find(k).isPresent(), k);
            assertEquals(SettingKeys.defaults().get(k), SettingSpecs.find(k).get().def(), k);
            assertNull(SettingSpecs.validate(k, SettingKeys.defaults().get(k), ClanSettings.defaults()), k);
        }
        assertNotNull(SettingSpecs.validate(SettingKeys.HOME_SET_ROLE, "3", ClanSettings.defaults()));
        assertNotNull(SettingSpecs.validate(SettingKeys.HOME_WARMUP, "-1", ClanSettings.defaults()));
        assertNotNull(SettingSpecs.validate(SettingKeys.HOME_ENABLED, "maybe", ClanSettings.defaults()));
    }

    @Test
    void clanHomeJsonRoundTripAndFitsTheColumn() {
        ClanHome h = new ClanHome("survival2", "cobblegames:resource_world_nether", -123456, -64, 654321, -180, 90, UUID.randomUUID(), UUID.randomUUID());
        assertTrue(h.fits(), h.toJson());
        assertTrue(h.toJson().length() <= 255);
        assertEquals(h, ClanHome.fromJson(h.toJson()));
        assertNull(ClanHome.fromJson("{bad"));
        assertNull(ClanHome.fromJson("{}"));
        ClanHome huge = new ClanHome("survival", "x".repeat(200), 0, 0, 0, 0, 0, UUID.randomUUID(), UUID.randomUUID());
        assertFalse(huge.fits());
        assertEquals("home:42", ClanHome.key(42));
    }

    @Test
    void guardBlacklistParsesTheEssentialsGuardFile() {
        String json = "{\"blockedTeleportDimensions\":[\"minigame:minigame\",\" Cobbleroyale:Arena \",\"\"],\"bypassPermission\":\"x\"}";
        assertEquals(Set.of("minigame:minigame", "cobbleroyale:arena"), GuardBlacklist.parse(json));
        assertTrue(GuardBlacklist.parse("[]").isEmpty());
        assertTrue(GuardBlacklist.parse("{}").isEmpty());
    }

    @Test
    void guardBlacklistReloadsOnlyWhenTheFileChangesAndKeepsTheLastGoodSet(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path f = dir.resolve("g.json");
        GuardBlacklist g = new GuardBlacklist();
        assertFalse(g.reload(f));                       // missing file
        java.nio.file.Files.writeString(f, "{\"blockedTeleportDimensions\":[\"a:b\"]}");
        assertTrue(g.reload(f));
        assertEquals(Set.of("a:b"), g.dimensions());
        assertFalse(g.reload(f));                       // unchanged mtime
        java.nio.file.Files.writeString(f, "{ not json");
        java.nio.file.Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertFalse(g.reload(f));
        assertEquals(Set.of("a:b"), g.dimensions(), "a broken file keeps the last good list");
    }
}
