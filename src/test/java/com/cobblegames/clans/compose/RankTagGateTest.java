package com.cobblegames.clans.compose;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.sync.SettingsHolder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RankTagGateTest {
    private static final UUID RANKED = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID PLAIN = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private final Set<UUID> ranked = ConcurrentHashMap.newKeySet();

    private LuckPermsPort lp() {
        LuckPermsPort off = LuckPermsPort.unavailable();
        return new LuckPermsPort() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<Optional<String>> paidRankGroup(UUID u, Map<String, String> m) {
                assertEquals("aprendiz", m.get("aprendiz"), "tierGroups parsed from the settings");
                return CompletableFuture.completedFuture(ranked.contains(u) ? Optional.of("aprendiz") : Optional.empty());
            }
            @Override public CompletableFuture<Boolean> grantNode(UUID u, String n) { return off.grantNode(u, n); }
            @Override public CompletableFuture<Boolean> revokeNode(UUID u, String n) { return off.revokeNode(u, n); }
            @Override public CompletableFuture<Integer> sweepNodes(String p) { return off.sweepNodes(p); }
            @Override public CompletableFuture<Boolean> visible(UUID u, String n) { return off.visible(u, n); }
        };
    }

    @Test
    void onlyPaidRanksWearTheTag() {
        ranked.add(RANKED);
        RankTagGate g = new RankTagGate(lp(), new SettingsHolder(), () -> List.of("aprendiz", "titan"));
        g.onJoin(RANKED);
        g.onJoin(PLAIN);
        assertTrue(g.allows(RANKED));
        assertFalse(g.allows(PLAIN));
        assertFalse(g.allows(UUID.randomUUID()), "unknown player = no tag");
    }

    @Test
    void rankBoughtWhileOnlineShowsOnRecheckAndFiresOnce() {
        RankTagGate g = new RankTagGate(lp(), new SettingsHolder(), () -> List.of("aprendiz"));
        AtomicInteger fired = new AtomicInteger();
        g.addListener(fired::incrementAndGet);
        g.onJoin(PLAIN);
        assertFalse(g.allows(PLAIN));
        assertEquals(0, fired.get(), "false -> false is no change");
        ranked.add(PLAIN);
        g.recheckAll();
        assertTrue(g.allows(PLAIN));
        g.recheckAll();
        assertEquals(1, fired.get());
        g.onQuit(PLAIN);
        assertFalse(g.allows(PLAIN));
        g.recheckAll();
        assertFalse(g.known(PLAIN).isPresent(), "a late answer never re-adds a player who left");
    }

    @Test
    void killSwitchGivesEveryoneTheTag() {
        SettingsHolder s = new SettingsHolder();
        s.publish(new ClanSettings(Map.of(SettingKeys.TAG_NEEDS_RANK, "false")));
        RankTagGate g = new RankTagGate(lp(), s, () -> List.of("aprendiz"));
        g.onJoin(PLAIN);
        assertTrue(g.allows(PLAIN));
    }

    @Test
    void withoutLuckPermsNobodyWearsIt() {
        RankTagGate g = new RankTagGate(LuckPermsPort.unavailable(), new SettingsHolder(), () -> List.of("aprendiz"));
        g.onJoin(RANKED);
        assertFalse(g.allows(RANKED));
    }
}
