package com.cobblegames.clans.xp;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Real-time clan XP (0.1.6). Everything runs on the clans DB thread; callers on the server thread only enqueue. Registered in the ServiceRegistry on every node
 * (display nodes only publish the gate state).
 */
public interface LiveXpService {
    /** A (clan, week) whose points were just written by the mission flusher. */
    record Pair(long clanId, int weekId) {}

    void start();
    void stop();

    /** DB thread, after a flusher batch committed. Cheap no-op while the mode is not effective. */
    void onProgress(Collection<Pair> pairs);

    /** Reconcile one clan now (tests, admin). */
    CompletableFuture<Outcome> reconcile(long clanId, int weekId);

    /** One change-driven sweep now (admin / tests). {@code full} = reconcile every clan with activity. Completes with the number of clans that got credit. */
    CompletableFuture<Integer> sweep(boolean full);

    CompletableFuture<List<String>> estado();
    CompletableFuture<List<String>> revertir(int weekId, long clanId, boolean confirm);
    CompletableFuture<List<String>> verificar(int weekId);
    CompletableFuture<List<String>> corregir(int weekId, boolean confirm);

    /** Result of one reconcile: {@code status} "OK" or the reason it did nothing. */
    record Outcome(String status, long delta, long total) {
        public boolean credited() { return delta > 0; }
        static Outcome skip(String why) { return new Outcome(why, 0L, 0L); }
    }
}
