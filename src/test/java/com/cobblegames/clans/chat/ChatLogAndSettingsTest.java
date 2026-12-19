package com.cobblegames.clans.chat;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.SettingSpecs;
import com.cobblegames.clans.model.SettingKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChatLogAndSettingsTest {
    @Test
    void logLinesAreTabSeparatedAndRollPastTheLimit(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("logs").resolve("riskersclans-chat.log");
        ChatLog log = new ChatLog(f, () -> 1, () -> 2);                  // limit 1 KB, keep 2
        UUID u = UUID.randomUUID();
        log.append(0L, "survival", 7L, "[T]", u, "Ash", "hola\tmundo\nnueva");
        log.flushForTest();
        String line = Files.readString(f);
        String[] cols = line.trim().split("\t");
        assertEquals(7, cols.length, line);
        assertEquals("survival", cols[1]);
        assertEquals("7", cols[2]);
        assertEquals(u.toString(), cols[4]);
        assertEquals("hola mundo nueva", cols[6]);
        for (int i = 0; i < 40; i++) log.append(0L, "survival", 7L, "[T]", u, "Ash", "x".repeat(100));
        log.flushForTest();
        assertTrue(Files.exists(dir.resolve("logs").resolve("riskersclans-chat.log.1")));
        assertTrue(Files.size(f) <= 1100);
        assertFalse(Files.exists(dir.resolve("logs").resolve("riskersclans-chat.log.3")), "keep = 2");
    }

    @Test
    void chatSettingsHaveSpecsSafeDefaultsAndBounds() {
        for (String k : List.of("chatEnabled", "chatToggleIntercept", "chatMaxLength", "chatCooldownMs", "chatLogEnabled", "chatLogMaxKb",
                "chatLogKeep", "chatRedisWarnSec", "chatToggleTtlHours")) {
            assertTrue(SettingSpecs.find(k).isPresent(), k);
            assertEquals(SettingSpecs.defaults().get(k), SettingKeys.defaults().get(k), "defaults agree for " + k);
        }
        ClanSettings d = ClanSettings.defaults();
        assertTrue(d.bool(SettingKeys.CHAT_ENABLED));
        assertEquals(200, d.num(SettingKeys.CHAT_MAX_LENGTH));
        assertNull(SettingSpecs.validate("chatCooldownMs", "0", d));
        assertNotNull(SettingSpecs.validate("chatCooldownMs", "-1", d));
        assertNotNull(SettingSpecs.validate("chatMaxLength", "1000", d));
        assertNotNull(SettingSpecs.validate("chatEnabled", "quizas", d));
    }

    @Test
    void chatConfigDefaultsValidate() {
        ClansConfig c = new ClansConfig();
        assertEquals(List.of("cc"), c.chat.aliases);
        assertEquals("riskers_clans.chat.spy", c.permissions.chatSpy);
        c.chat.aliases.add("clan");
        assertTrue(c.validate().stream().anyMatch(p -> p.contains("chat.aliases")));
    }
}
