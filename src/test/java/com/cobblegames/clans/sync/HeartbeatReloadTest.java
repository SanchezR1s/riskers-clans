package com.cobblegames.clans.sync;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.ReloadParticipant;
import com.cobblegames.clans.node.NodeMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** C12: "recargar todos" token, autoReloadSeconds, and the cluster config hash. No DB: afterBeat is the DB-thread step after the heartbeat tx. */
class HeartbeatReloadTest {
    @TempDir Path dir;

    private final AtomicInteger swaps = new AtomicInteger();
    private ClansConfig cfg;
    private ConfigManager cm;
    private NodeHeartbeat hb;

    private void setUp(int autoReloadSeconds) throws Exception {
        cm = new ConfigManager(dir);
        cfg = new ClansConfig();
        cfg.nodeId = "t";
        cfg.nodeMode = NodeMode.DISPLAY;
        cfg.sync.autoReloadSeconds = autoReloadSeconds;
        ConfigManager.writeAtomic(dir.resolve("config.json"), ConfigManager.GSON.toJson(cfg));
        cm.loadInitial();
        cm.register(new ReloadParticipant() {
            public String name() { return "prueba"; }
            public Runnable prepare(Path d) throws Exception {
                if (Files.exists(d.resolve("roto.json"))) throw new IllegalStateException("roto.json a medias");
                return swaps::incrementAndGet;
            }
        });
        hb = new NodeHeartbeat(null, null, cm::current, dir, "test");
        hb.bindConfig(cm, null);
    }

    @Test
    void theRequestTokenTriggersExactlyOneReloadPerNode() throws Exception {
        setUp(0);
        hb.afterBeat(Optional.empty());               // first beat: learns the current token, no reload
        assertEquals(0, swaps.get());
        hb.afterBeat(Optional.of("token-1"));         // a new token = recargar todos
        assertEquals(1, swaps.get());
        hb.afterBeat(Optional.of("token-1"));         // same token on the next beats
        hb.afterBeat(Optional.of("token-1"));
        assertEquals(1, swaps.get(), "exactly one reload per request");
        hb.afterBeat(Optional.of("token-2"));
        assertEquals(2, swaps.get());
    }

    @Test
    void aNodeThatBootsAfterTheRequestDoesNotReloadOnTheOldToken() throws Exception {
        setUp(0);
        hb.afterBeat(Optional.of("viejo"));           // first beat sees an existing token: its files are already fresh from boot
        assertEquals(0, swaps.get());
    }

    @Test
    void aHalfWrittenFileIsRejectedAndTheOldStateStays() throws Exception {
        setUp(0);
        hb.afterBeat(Optional.empty());
        Files.writeString(dir.resolve("roto.json"), "{", StandardCharsets.UTF_8);
        ClansConfig before = cm.current();
        hb.afterBeat(Optional.of("t1"));
        assertEquals(0, swaps.get(), "nothing swapped");
        assertSame(before, cm.current());
        Files.delete(dir.resolve("roto.json"));
        hb.afterBeat(Optional.of("t2"));
        assertEquals(1, swaps.get(), "recovers once the file is whole");
    }

    @Test
    void autoReloadFollowsChangedFilesOnlyWhenEnabled() throws Exception {
        setUp(30);
        Files.writeString(dir.resolve("messages_es.json"), "{\"a\":\"b\"}", StandardCharsets.UTF_8);
        hb.afterBeat(Optional.empty());               // first beat only learns the token... and sees the changed file
        assertEquals(1, swaps.get(), "hash differs from the one at start");
        hb.afterBeat(Optional.empty());
        assertEquals(1, swaps.get(), "no change, no reload");

        setUp(0);
        swaps.set(0);
        Files.writeString(dir.resolve("messages_es.json"), "{\"a\":\"c\"}", StandardCharsets.UTF_8);
        hb.afterBeat(Optional.empty());
        hb.afterBeat(Optional.empty());
        assertEquals(0, swaps.get(), "autoReloadSeconds 0 = off");
    }

    @Test
    void theClusterHashIgnoresNodeLocalFilesButTheLocalHashSeesThem() throws Exception {
        Files.writeString(dir.resolve("messages_es.json"), "{\"a\":\"b\"}", StandardCharsets.UTF_8);
        String a = NodeHeartbeat.configHash(dir);
        String la = NodeHeartbeat.localHash(dir);
        Files.writeString(dir.resolve("tuning.json"), "{\"week\":{\"tickSeconds\":30}}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("config.json"), "{}", StandardCharsets.UTF_8);
        assertEquals(a, NodeHeartbeat.configHash(dir), "tuning.json and config.json differ per node by design");
        assertNotEquals(la, NodeHeartbeat.localHash(dir));
        Files.writeString(dir.resolve("messages_es.json"), "{\"a\":\"z\"}", StandardCharsets.UTF_8);
        assertNotEquals(a, NodeHeartbeat.configHash(dir), "a shared file that differs is the mismatch /clanadmin nodos shows");
    }
}
