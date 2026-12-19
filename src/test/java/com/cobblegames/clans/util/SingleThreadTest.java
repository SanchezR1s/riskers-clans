package com.cobblegames.clans.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SingleThreadTest {
    @Test
    void closeNeverBlocksAndDropsDelayedTasksButKeepsQueuedWork() throws Exception {
        SingleThread t = new SingleThread("test-st");
        java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        t.schedule(() -> ran.addAndGet(100), 40_000L);          // like releaseLater(): must not delay the stop
        t.run(() -> { Thread.sleep(150); ran.incrementAndGet(); });
        long start = System.nanoTime();
        t.close();
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(ms < 100, "close() blocked for " + ms + " ms");
        Thread.sleep(500);
        assertEquals(1, ran.get());                           // queued immediate work finished, the 40 s task was dropped
    }

    @Test
    void awaitAndKillReturnsOnceIdle() {
        SingleThread t = new SingleThread("test-st2");
        t.run(() -> { });
        long start = System.nanoTime();
        t.awaitAndKill(5_000L);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1_000);
    }
}
