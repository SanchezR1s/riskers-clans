package com.cobblegames.clans.db;

import com.cobblegames.clans.util.SingleThread;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

/**
 * The RiskersClans-DB thread. All JDBC, all periodic jobs (poll, flush, lease renewal, weekly close, workers) are scheduled here
 * so ordering is trivially safe. Long jobs (weekly close) run in batches of about 10 clans per transaction and yield between batches.
 */
public final class DbExecutor implements AutoCloseable {
    private final SingleThread thread = new SingleThread("RiskersClans-DB");

    public <T> CompletableFuture<T> submit(Callable<T> task) { return thread.submit(task); }
    public CompletableFuture<Void> run(SingleThread.ThrowingRunnable task) { return thread.run(task); }
    public ScheduledFuture<?> every(Runnable r, long initialDelayMs, long delayMs) { return thread.scheduleWithFixedDelay(r, initialDelayMs, delayMs); }
    public ScheduledFuture<?> later(Runnable r, long delayMs) { return thread.schedule(r, delayMs); }
    /** F3: re-arming task on the DB thread; the period is read from {@code periodMs} after every run (live config), clamped to [minMs, maxMs]. */
    public com.cobblegames.clans.util.Periodic periodic(Runnable r, long firstDelayMs, java.util.function.LongSupplier periodMs, long minMs, long maxMs) {
        return new com.cobblegames.clans.util.Periodic(thread::schedule, r, periodMs, minMs, maxMs).start(firstDelayMs);
    }
    public boolean isCurrent() { return thread.isCurrent(); }

    public void assertOnDbThread() {
        if (!thread.isCurrent()) throw new IllegalStateException("JDBC outside the RiskersClans-DB thread: " + Thread.currentThread().getName());
    }

    @Override public void close() { thread.close(); }
    /** Blocks: only from a non-server thread (the RiskersClans-Stop thread). */
    public void closeAndWait(long timeoutMs) { thread.awaitAndKill(timeoutMs); }
}
