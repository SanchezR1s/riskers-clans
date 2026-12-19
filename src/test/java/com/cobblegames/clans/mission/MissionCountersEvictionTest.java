package com.cobblegames.clans.mission;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.cobblegames.clans.model.MissionType;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MissionCountersEvictionTest {
    @Test
    void pointsAddedAroundEvictionAreNeverLost() throws Exception {
        MissionCounters c = new MissionCounters();
        UUID p = UUID.randomUUID();
        MissionType type = MissionType.values()[0];
        long total = 0, drained = 0;
        Thread writer = new Thread(() -> { for (int i = 0; i < 200_000; i++) c.add(p, 1L, 20261026, type, 1); });
        writer.start();
        while (writer.isAlive()) {
            for (MissionCounters.Agg a : c.drainAggregates()) drained += a.points();
        }
        for (int i = 0; i < 5; i++) for (MissionCounters.Agg a : c.drainAggregates()) drained += a.points();
        assertEquals(200_000L, drained);
        assertEquals(0L, c.dropped(), "no event may be dropped by the evictor racing a fresh cell");
    }

    @Test
    void manyWritersAndASpinningDrainerNeverLoseOrDropAPoint() throws Exception {
        MissionCounters c = new MissionCounters();
        MissionType type = MissionType.values()[0];
        java.util.UUID[] players = {java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID()};
        java.util.concurrent.atomic.AtomicLong drained = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicInteger alive = new java.util.concurrent.atomic.AtomicInteger(players.length);
        Thread[] writers = new Thread[players.length];
        for (int w = 0; w < writers.length; w++) {
            final java.util.UUID p = players[w];
            writers[w] = new Thread(() -> {
                for (int i = 0; i < 100_000; i++) c.add(p, 1L, 20261026, type, 1);
                alive.decrementAndGet();
            });
        }
        for (Thread t : writers) t.start();
        while (alive.get() > 0) for (MissionCounters.Agg a : c.drainAggregates()) drained.addAndGet(a.points());
        for (Thread t : writers) t.join();
        for (int i = 0; i < 5; i++) for (MissionCounters.Agg a : c.drainAggregates()) drained.addAndGet(a.points());
        assertEquals(300_000L, drained.get());
        assertEquals(0L, c.dropped());
    }
}
