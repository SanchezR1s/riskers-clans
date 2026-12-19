package com.cobblegames.clans.util;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * F3: a task that re-arms itself with a period read ONCE per run from a supplier (a volatile read of the live config/tuning), so a changed
 * period applies from the next run without restarting anything. The period is clamped to [minMs, maxMs]. {@link #stop()} cancels.
 * A run that throws is swallowed (and re-armed) so one bad pass never ends the schedule.
 *
 * <p>The delay between the END of one run and the start of the next is the period (fixed-delay semantics, like the
 * {@code scheduleWithFixedDelay} it replaces).
 */
public final class Periodic {
    /** Where the next run is scheduled: a ScheduledExecutorService or {@code SingleThread::schedule}. */
    @FunctionalInterface
    public interface Scheduler { ScheduledFuture<?> schedule(Runnable r, long delayMs); }

    private final Scheduler scheduler;
    private final Runnable task;
    private final LongSupplier periodMs;
    private final long minMs;
    private final long maxMs;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile ScheduledFuture<?> next;
    private volatile long dueAtMs;
    private static final java.util.Set<Periodic> LIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public Periodic(ScheduledExecutorService exec, Runnable task, LongSupplier periodMs, long minMs, long maxMs) {
        this((r, d) -> exec.schedule(r, d, TimeUnit.MILLISECONDS), task, periodMs, minMs, maxMs);
    }

    public Periodic(Scheduler scheduler, Runnable task, LongSupplier periodMs, long minMs, long maxMs) {
        this.scheduler = scheduler;
        this.task = task;
        this.periodMs = periodMs;
        this.minMs = minMs;
        this.maxMs = Math.max(minMs, maxMs);
    }

    public long clamp(long v) { return Math.max(minMs, Math.min(maxMs, v)); }

    public Periodic start(long firstDelayMs) {
        LIVE.add(this);
        arm(Math.max(0, firstDelayMs));
        return this;
    }

    private void arm(long delayMs) {
        if (cancelled.get()) return;
        try {
            synchronized (this) {
                dueAtMs = System.currentTimeMillis() + delayMs;
                next = scheduler.schedule(this::run, delayMs);
            }
        } catch (RuntimeException rejected) {
            cancelled.set(true); // executor shut down
        }
    }

    private void run() {
        if (cancelled.get()) return;
        try { task.run(); }
        catch (Throwable t) { com.cobblegames.clans.ClansMod.LOGGER.warn("[RiskersClans] tarea periodica fallo: {}", t.toString()); }
        long p;
        try { p = clamp(periodMs.getAsLong()); } catch (RuntimeException e) { p = minMs; }
        arm(p);
    }

    /**
     * A shorter period must not wait for the old one to play out: when the run already pending is due later than the (now live) period,
     * cancel it and re-arm at the new period. Never touches a run in progress or a longer period.
     */
    public synchronized void rearmIfShorter() {
        if (cancelled.get()) return;
        ScheduledFuture<?> f = next;
        if (f == null || f.isDone()) return;
        long p;
        try { p = clamp(periodMs.getAsLong()); } catch (RuntimeException e) { return; }
        if (dueAtMs - System.currentTimeMillis() > p && f.cancel(false)) arm(p);
    }

    /** After a successful reload (DB thread): applies {@link #rearmIfShorter()} to every live periodic task. */
    public static void rearmAllIfShorter() {
        for (Periodic p : LIVE) {
            try { p.rearmIfShorter(); } catch (RuntimeException ignored) { /* one task never blocks the others */ }
        }
    }

    public void stop() {
        LIVE.remove(this);
        cancelled.set(true);
        ScheduledFuture<?> f = next;
        if (f != null) f.cancel(false);
    }

    public boolean stopped() { return cancelled.get(); }
}
