package com.cobblegames.clans.util;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * One named daemon thread with scheduling. The only way this mod runs blocking work: DB thread, economy thread, Redis thread.
 * Nothing that can block (JDBC, Redis, HTTP, disk, Impactor) ever runs anywhere else (owner rule: not even bounded waits on the server thread).
 */
public final class SingleThread implements AutoCloseable {
    private final ScheduledThreadPoolExecutor exec;
    private volatile Thread thread;
    private final String name;

    public SingleThread(String name) {
        this.name = name;
        this.exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            thread = t;
            return t;
        });
        this.exec.setRemoveOnCancelPolicy(true);
        this.exec.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.exec.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    public String name() { return name; }

    public boolean isCurrent() { return Thread.currentThread() == thread; }

    /** Runs the callable on this thread. A closed executor yields a failed future, never an exception at the call site. */
    public <T> CompletableFuture<T> submit(Callable<T> task) {
        CompletableFuture<T> f = new CompletableFuture<>();
        try {
            exec.execute(() -> {
                try { f.complete(task.call()); } catch (Throwable t) { f.completeExceptionally(t); }
            });
        } catch (RejectedExecutionException e) {
            f.completeExceptionally(e);
        }
        return f;
    }

    public CompletableFuture<Void> run(ThrowingRunnable task) {
        return submit(() -> { task.run(); return null; });
    }

    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable r, long initialDelayMs, long delayMs) {
        return exec.scheduleWithFixedDelay(guarded(r), initialDelayMs, delayMs, TimeUnit.MILLISECONDS);
    }

    public ScheduledFuture<?> schedule(Runnable r, long delayMs) {
        return exec.schedule(guarded(r), delayMs, TimeUnit.MILLISECONDS);
    }

    /** A throwing periodic task must not cancel its schedule. */
    private Runnable guarded(Runnable r) {
        return () -> {
            try { r.run(); } catch (Throwable t) { com.cobblegames.clans.ClansMod.LOGGER.warn("[RiskersClans] {} task failed: {}", name, t.toString()); }
        };
    }

    @FunctionalInterface
    public interface ThrowingRunnable { void run() throws Exception; }

    /**
     * Never blocks the caller (safe on the server thread): stops accepting work, drops delayed/periodic tasks, lets already-queued immediate
     * tasks finish, and a daemon thread force-kills the leftovers after 10 s.
     */
    @Override public void close() {
        exec.shutdown();
        Thread reaper = new Thread(() -> awaitAndKill(10_000L), name + "-Reaper");
        reaper.setDaemon(true);
        reaper.start();
    }

    /** Stops accepting work (queued immediate tasks still run). Never blocks. */
    public void shutdownQuietly() { exec.shutdown(); }

    /** BLOCKS up to timeoutMs: call only from a non-server thread. Then interrupts whatever is left. */
    public void awaitAndKill(long timeoutMs) {
        exec.shutdown();
        try { exec.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        exec.shutdownNow();
    }
}
