package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.store.Daos;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Skeleton of one close step. Targets are read once; the work is then done in batches of about 10 clans per transaction. Every batch transaction
 * starts with {@code JobDao.holdsEpoch} (fencing: a lease owner that woke up after a stall aborts before mutating anything) and renews the lease.
 * Steps are idempotent: a re-run after a crash finds its own markers/idempotency keys and skips what is done.
 * <p>{@link #runAll} executes the same logic inside ONE caller-owned transaction (the simulator rolls it back).
 */
abstract class AbstractStep implements CloseStepHandler {
    static final int BATCH = 10;
    static final long PAUSE_MS = 120L;
    static final long LEASE_TTL_S = 120L;

    protected final Daos daos;
    private final Map<String, Long> stats = new ConcurrentHashMap<>();

    protected AbstractStep(Daos daos) { this.daos = daos; }

    /** Step number stored in clan_jobs.step (1..7). */
    static int jobStep(CloseStep s) { return s.ordinal() + 1; }

    /** Ids to process, read in the step's first transaction. Default: a single pseudo target. */
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException { return List.of(0L); }

    protected abstract void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException;

    /** Runs once after every batch, in its own fenced transaction (global work such as ranking). */
    protected void finish(Tx tx, CloseContext c) throws SQLException { }

    /** Runs once after the last transaction committed, outside any transaction (side effects such as announcements). Skipped in dry runs. */
    protected void afterCommit(CloseContext c) { }

    protected final void stat(String key, long delta) { stats.merge(key, delta, Long::sum); }

    /** Counters of the last run, for the simulator report. */
    final Map<String, Long> stats() { return Map.copyOf(stats); }

    final void resetStats() { stats.clear(); }

    @Override
    public final void run(CloseContext c) throws Exception {
        resetStats();
        List<Long> all = DbCalls.tx(c.db(), tx -> {
            fence(tx, c);
            return targets(tx, c);
        });
        for (List<Long> batch : partition(all, BATCH)) {
            DbCalls.tx(c.db(), tx -> {
                fence(tx, c);
                process(tx, c, batch);
                return null;
            });
            Thread.sleep(PAUSE_MS);
        }
        DbCalls.tx(c.db(), tx -> {
            fence(tx, c);
            finish(tx, c);
            return null;
        });
        afterCommit(c);
    }

    /** Whole step inside the caller's transaction (simulation). No sleeping, no side effects after commit. */
    final void runAll(Tx tx, CloseContext c) throws SQLException {
        resetStats();
        List<Long> all = targets(tx, c);
        for (List<Long> batch : partition(all, BATCH)) process(tx, c, batch);
        finish(tx, c);
    }

    /** Throws {@link LeaseLostException} when this node no longer owns the (week, step) lease; otherwise extends it. */
    private void fence(Tx tx, CloseContext c) throws SQLException {
        int step = jobStep(step());
        if (!daos.jobs().holdsEpoch(tx, c.weekId(), step, c.ownerEpoch())) throw new LeaseLostException(c.weekId(), step());
        daos.jobs().renew(tx, c.weekId(), step, c.ownerEpoch(), tx.now(), Tuning.current().get(Tuning.WEEK_LEASE_TTL));
    }

    static <T> List<List<T>> partition(List<T> list, int size) {
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i += size) out.add(list.subList(i, Math.min(list.size(), i + size)));
        return out;
    }
}
