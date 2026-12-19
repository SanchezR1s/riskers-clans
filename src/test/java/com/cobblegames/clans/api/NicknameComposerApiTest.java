package com.cobblegames.clans.api;

import com.cobblegames.clans.node.NodeState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NicknameComposerApiTest {
    @Test
    void fallbackOwnsOnlyWhileTheNodeCanStillStartTheComposer() {
        assertEquals(true, NicknameComposerApi.fallbackOwns(true, true, null), "server still starting");
        assertEquals(true, NicknameComposerApi.fallbackOwns(true, true, NodeState.BOOTING));
        assertEquals(true, NicknameComposerApi.fallbackOwns(true, true, NodeState.DB_DOWN));
        assertEquals(true, NicknameComposerApi.fallbackOwns(true, true, NodeState.DB_DOWN, 1000, 300000), "within grace");
        assertEquals(false, NicknameComposerApi.fallbackOwns(true, true, NodeState.DB_DOWN, 300000, 300000), "grace over: Gyms legacy writer takes over");
        assertEquals(false, NicknameComposerApi.fallbackOwns(true, true, NodeState.DISABLED), "boot failed for good");
        assertEquals(false, NicknameComposerApi.fallbackOwns(true, true, NodeState.READY), "up without the composer module");
        assertEquals(false, NicknameComposerApi.fallbackOwns(true, true, NodeState.READ_ONLY));
        assertEquals(false, NicknameComposerApi.fallbackOwns(true, false, null), "invalid config: mod disabled");
        assertEquals(false, NicknameComposerApi.fallbackOwns(false, true, null), "no Carbon");
    }
}
