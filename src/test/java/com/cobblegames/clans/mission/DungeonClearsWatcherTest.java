package com.cobblegames.clans.mission;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The live DawnDungeons file shape (schemaVersion 3, profiles[].playerId / clears). */
class DungeonClearsWatcherTest {
    private static final UUID A = UUID.fromString("92680446-b3e5-44e4-b2b5-95c4671a7345");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static String file(long a, Long b) {
        return "{\"schemaVersion\":3,\"profiles\":[{\"playerId\":\"" + A + "\",\"currentStreak\":0,\"clears\":" + a + ",\"failures\":1}"
                + (b == null ? "" : ",{\"playerId\":\"" + B + "\",\"clears\":" + b + "}") + ",{\"playerId\":\"bad\"}],\"awardOperations\":[]}";
    }

    @Test
    void parsesTheLiveShapeAndSkipsBrokenProfiles() {
        Map<UUID, Long> m = DungeonClearsWatcher.parse(JsonParser.parseString(file(3, 7L)));
        assertEquals(Map.of(A, 3L, B, 7L), m);
        assertThrows(IllegalStateException.class, () -> DungeonClearsWatcher.parse(JsonParser.parseString("{\"x\":1}")));
    }

    @Test
    void onlyNewClearsCount() {
        Map<UUID, Long> before = DungeonClearsWatcher.parse(JsonParser.parseString(file(3, null)));
        Map<UUID, Long> after = DungeonClearsWatcher.parse(JsonParser.parseString(file(5, 1L)));
        assertEquals(Map.of(A, 2L, B, 1L), DungeonClearsWatcher.diff(before, after), "A +2, B is a new profile with its first clear");
        assertTrue(DungeonClearsWatcher.diff(after, before).isEmpty(), "a lower count (reset) never counts");
        assertEquals(10L, DungeonClearsWatcher.diff(Map.of(A, 0L), Map.of(A, 500L)).get(A), "a corrupt jump is capped");
    }
}
