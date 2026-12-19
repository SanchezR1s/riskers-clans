package com.cobblegames.clans.sync;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.sync.SnapshotBuilder.Loaded;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotFileAndWireTest {
    @TempDir Path dir;

    // ---- cache-snapshot.json -------------------------------------------------------------------------------------------------

    private ClanSnapshot sample() {
        SnapshotBuilder b = new SnapshotBuilder();
        UUID leader = TestRows.uuid(1), member = TestRows.uuid(2);
        b.put(new Loaded(TestRows.clan(5, "Los Ñandues", 4, ClanState.GRACE, 9, leader),
                List.of(TestRows.member(leader, 5, ClanRole.LEADER, 10, "Ana"), TestRows.member(member, 5, ClanRole.MEMBER, 20, "Bob")),
                List.of(new MissionRow(5, 20261019, 0, MissionType.GRAN_META, 1000, 250, 1),
                        new MissionRow(5, 20261019, 1, MissionType.CAPTURADORES, 80, 12, 2)),
                List.of()));
        return b.build(new DefaultViewAssembler(() -> 10_000_000L), ClanSettings.defaults(), 321L, 123456789L, false);
    }

    @Test
    void snapshotFileRoundTripsAndComesBackStale() throws IOException {
        JsonSnapshotFile f = new JsonSnapshotFile(dir.resolve("cache-snapshot.json"));
        ClanSnapshot s = sample();
        f.write(s);
        ClanSnapshot back = f.read().orElseThrow();
        assertEquals(s.clans(), back.clans());
        assertEquals(s.players(), back.players());
        assertEquals(s.ranking(), back.ranking());
        assertEquals(321L, back.lastSeq());
        assertEquals(123456789L, back.builtAtMs());
        assertTrue(back.stale());
        assertFalse(s.stale());
        assertFalse(Files.exists(dir.resolve("cache-snapshot.json.tmp")));
    }

    @Test
    void missingOrCorruptSnapshotFileYieldsEmpty() throws IOException {
        JsonSnapshotFile f = new JsonSnapshotFile(dir.resolve("cache-snapshot.json"));
        assertEquals(Optional.empty(), f.read());
        Files.writeString(dir.resolve("cache-snapshot.json"), "{ truncated", StandardCharsets.UTF_8);
        assertEquals(Optional.empty(), f.read());
        Files.writeString(dir.resolve("cache-snapshot.json"), "{\"format\":99}", StandardCharsets.UTF_8);
        assertEquals(Optional.empty(), f.read());
    }

    // ---- RESP codec and redis payloads ---------------------------------------------------------------------------------------

    private static Object parse(String wire) throws IOException {
        return Resp.read(new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void respEncodesCommandsAsBulkArrays() {
        assertEquals("*3\r\n$7\r\nPUBLISH\r\n$1\r\nc\r\n$3\r\n1:2\r\n", new String(Resp.encode("PUBLISH", "c", "1:2"), StandardCharsets.UTF_8));
        // length is in BYTES, not chars
        assertEquals("*2\r\n$3\r\nSET\r\n$2\r\nñ\r\n", new String(Resp.encode("SET", "ñ"), StandardCharsets.UTF_8));
    }

    @Test
    void respDecodesEveryReplyType() throws IOException {
        assertEquals("OK", parse("+OK\r\n"));
        assertEquals(5L, parse(":5\r\n"));
        assertEquals("hola", parse("$4\r\nhola\r\n"));
        assertEquals(null, parse("$-1\r\n"));
        assertEquals(List.of("message", "riskers:clans", "survival|7|12"),
                parse("*3\r\n$7\r\nmessage\r\n$13\r\nriskers:clans\r\n$13\r\nsurvival|7|12\r\n"));
        assertEquals(List.of("subscribe", "ch", 1L), parse("*3\r\n$9\r\nsubscribe\r\n$2\r\nch\r\n:1\r\n"));
        assertThrows(Resp.RedisError.class, () -> parse("-ERR bad\r\n"));
        assertThrows(IOException.class, () -> parse(""));
        assertThrows(IOException.class, () -> parse("$10\r\nshort\r\n"));
    }

    @Test
    void redisMessagesFromThisNodeAreIgnored() {
        assertEquals(7L, RespRedisNotifier.parseClanId("survival|7|12", "survival2"));
        assertEquals(-1L, RespRedisNotifier.parseClanId("survival|7|12", "survival"));
        assertEquals(-1L, RespRedisNotifier.parseClanId("garbage", "survival"));
        assertEquals(-1L, RespRedisNotifier.parseClanId("a|x|1", "b"));
    }

    // ---- node heartbeat config hash ------------------------------------------------------------------------------------------

    @Test
    void configHashCoversOnlyTheSharedCatalogFiles() throws IOException {
        assertEquals("", NodeHeartbeat.configHash(dir));
        Files.writeString(dir.resolve("config.json"), "{\"nodeId\":\"a\"}");
        Files.writeString(dir.resolve("cache-snapshot.json"), "{}");
        assertEquals("", NodeHeartbeat.configHash(dir));

        Files.writeString(dir.resolve("badwords.json"), "[\"x\"]");
        String h1 = NodeHeartbeat.configHash(dir);
        assertEquals(16, h1.length());
        Files.writeString(dir.resolve("config.json"), "{\"nodeId\":\"b\"}");
        assertEquals(h1, NodeHeartbeat.configHash(dir));
        Files.writeString(dir.resolve("badwords.json"), "[\"y\"]");
        assertFalse(h1.equals(NodeHeartbeat.configHash(dir)));
    }
}
