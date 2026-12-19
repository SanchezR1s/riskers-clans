package com.cobblegames.clans.tag;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.sync.SettingsHolder;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Owner 11-15: a cracked leader with a paid rank gets the rank tier (live case: R1P, leader with elite stuck at tier 1). */
class CrackedLeaderRankTest {
    private static final UUID LEADER = UUID.nameUUIDFromBytes("OfflinePlayer:Juicioso777".getBytes());
    private static final TagCatalog CAT = JsonTagCatalog.of(JsonTagCatalog.defaultJson());

    private static LuckPermsPort lp() {
        LuckPermsPort off = LuckPermsPort.unavailable();
        return new LuckPermsPort() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<Optional<String>> paidRankGroup(UUID u, Map<String, String> m) {
                return CompletableFuture.completedFuture(Optional.of("elite"));
            }
            @Override public CompletableFuture<Boolean> grantNode(UUID u, String n) { return off.grantNode(u, n); }
            @Override public CompletableFuture<Boolean> revokeNode(UUID u, String n) { return off.revokeNode(u, n); }
            @Override public CompletableFuture<Integer> sweepNodes(String p) { return off.sweepNodes(p); }
            @Override public CompletableFuture<Boolean> visible(UUID u, String n) { return off.visible(u, n); }
        };
    }

    private static DefaultTierResolver resolver(SettingsHolder s) {
        return new DefaultTierResolver(null, null, s, CAT, lp(), null, null);
    }

    @Test
    void crackedLeaderRankCountsByDefault() {
        TierMath.RankInfo r = resolver(new SettingsHolder()).fetchRank(LEADER, false).join();
        assertEquals(CAT.tierOfRank("elite"), r.tier());
        assertEquals(3, r.tier());
    }

    @Test
    void settingOffRestoresTheLevelOnlyRoute() {
        SettingsHolder s = new SettingsHolder();
        s.publish(new ClanSettings(Map.of(SettingKeys.CRACKED_LEADER_RANK, "false")));
        assertEquals(TierMath.RankInfo.NONE, resolver(s).fetchRank(LEADER, false).join());
        assertEquals(3, resolver(s).fetchRank(LEADER, true).join().tier(), "premium leaders are unaffected");
    }
}
