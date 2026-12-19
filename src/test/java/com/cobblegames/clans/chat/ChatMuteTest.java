package com.cobblegames.clans.chat;

import me.confuser.banmanager.common.api.BmAPI;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChatMuteTest {
    @Test
    void banManagerMuteIsReadThroughReflection() {
        ChatMute m = ChatMute.detect();
        UUID u = UUID.randomUUID();
        assertFalse(m.muted(u));
        BmAPI.MUTED.add(u);
        assertTrue(m.muted(u));
        BmAPI.MUTED.remove(u);
        assertFalse(m.muted(u));
    }

    @Test
    void noMuteSourceMeansNobodyIsMuted() {
        assertFalse(ChatMute.NONE.muted(UUID.randomUUID()));
    }
}
