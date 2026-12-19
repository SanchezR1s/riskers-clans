package com.cobblegames.clans.compose;

import com.cobblegames.clans.compose.NicknameComposerService.Owned;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FileOwnershipStoreTest {
    @Test
    void roundTripsTheWrittenListNewestFirst(@TempDir Path dir) throws Exception {
        FileOwnershipStore s = new FileOwnershipStore(FileOwnershipStore.defaultFile(dir));
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        Map<UUID, Owned> m = new LinkedHashMap<>();
        m.put(a, new Owned(List.of("<red>[X]</red> A", "A ")));
        m.put(b, new Owned(List.of("B")));
        s.save(m);
        assertEquals(m, s.load());
    }

    @Test
    void missingFileIsEmptyAndACorruptOneThrowsThenIsQuarantined(@TempDir Path dir) throws Exception {
        Path f = FileOwnershipStore.defaultFile(dir);
        FileOwnershipStore s = new FileOwnershipStore(f);
        assertTrue(s.load().isEmpty());
        Files.createDirectories(f.getParent());
        Files.writeString(f, "{not json");
        assertThrows(Exception.class, s::load);
        String aside = s.quarantine();
        assertNotNull(aside);
        assertFalse(Files.exists(f));
        assertTrue(Files.exists(Path.of(aside)));
        assertTrue(s.load().isEmpty());
    }

    @Test
    void entriesThatAreNotArraysOrUuidsAreSkipped(@TempDir Path dir) throws Exception {
        Path f = FileOwnershipStore.defaultFile(dir);
        Files.createDirectories(f.getParent());
        UUID a = UUID.randomUUID();
        Files.writeString(f, "{\"" + a + "\":[\"x\"],\"nope\":[\"y\"],\"" + UUID.randomUUID() + "\":{\"n\":\"old\"}}");
        assertEquals(Map.of(a, new Owned(List.of("x"))), new FileOwnershipStore(f).load());
    }
}
