package com.cobblegames.clans.chat;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.util.SingleThread;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * Rolling plain-text log of every clan chat message this node ORIGINATED (remote copies are logged by their own node): tab separated
 * {@code ts, node, clanId, tag, uuid, name, message}. Disk writes run on the {@code RiskersClans-ChatLog} thread; the server thread only enqueues.
 * Rolls to {@code .1 .. .N} past {@code maxKb}.
 */
public class ChatLog {
    private static final int MAX_PENDING = 2000;

    private final Path file;
    private final IntSupplier maxKb;
    private final IntSupplier keep;
    private volatile SingleThread io;
    private final AtomicInteger pending = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong dropped = new java.util.concurrent.atomic.AtomicLong();
    private volatile long lastDropWarn;

    public ChatLog(Path file, IntSupplier maxKb, IntSupplier keep) {
        this.file = file;
        this.maxKb = maxKb;
        this.keep = keep;
    }

    /** Test seam / disabled log. */
    protected ChatLog() { this(null, () -> 5120, () -> 5); }

    /** Never blocks. A backed-up queue drops lines rather than growing without bound. */
    public void append(long tsMs, String node, long clanId, String tag, java.util.UUID uuid, String name, String message) {
        if (file == null) return;
        if (pending.get() >= MAX_PENDING) {
            dropped.incrementAndGet();
            long now = System.currentTimeMillis();
            if (now - lastDropWarn > 60_000L) {
                lastDropWarn = now;
                ClansMod.LOGGER.warn("[RiskersClans] log del chat de clan atrasado: {} lineas descartadas (disco lento?)", dropped.get());
            }
            return;
        }
        String line = String.join("\t", Instant.ofEpochMilli(tsMs).toString(), ChatText.forLog(node), String.valueOf(clanId),
                ChatText.forLog(tag), uuid.toString(), ChatText.forLog(name), ChatText.forLog(message)) + "\n";
        SingleThread t = thread();
        pending.incrementAndGet();
        t.run(() -> {
            try {
                write(line);
            } finally {
                pending.decrementAndGet();
            }
        }).exceptionally(e -> null);
    }

    private synchronized SingleThread thread() {
        if (io == null) io = new SingleThread("RiskersClans-ChatLog");
        return io;
    }

    private void write(String line) {
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file) && Files.size(file) > maxKb.getAsInt() * 1024L) roll();
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            ClansMod.LOGGER.warn("[RiskersClans] no se pudo escribir el log del chat de clan: {}", e.toString());
        }
    }

    private void roll() throws IOException {
        int n = Math.max(1, keep.getAsInt());
        Path last = file.resolveSibling(file.getFileName() + "." + n);
        Files.deleteIfExists(last);
        for (int i = n - 1; i >= 1; i--) {
            Path from = file.resolveSibling(file.getFileName() + "." + i);
            if (Files.exists(from)) Files.move(from, file.resolveSibling(file.getFileName() + "." + (i + 1)), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.move(file, file.resolveSibling(file.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Test helper: waits (test thread only) for queued lines. */
    public void flushForTest() throws Exception {
        SingleThread t = io;
        if (t != null) t.submit(() -> null).get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Never blocks. */
    public void close() {
        SingleThread t = io;
        if (t != null) t.close();
    }
}
