package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What a transaction body hands back: the Result plus the work to do AFTER the commit (clans to refresh in the snapshot, notifications).
 * A body may be re-run after a deadlock retry, so side effects are only described here and executed once, after the commit.
 */
final class Outcome<T> {
    final Result<T> result;
    final Set<Long> refresh = new LinkedHashSet<>();
    final List<Runnable> after = new ArrayList<>();

    private Outcome(Result<T> result) { this.result = result; }

    static <T> Outcome<T> ok(T value) { return new Outcome<>(Result.ok(value)); }
    static <T> Outcome<T> err(ErrorCode code) { return new Outcome<>(Result.err(code)); }
    static <T> Outcome<T> err(ErrorCode code, String detail) { return new Outcome<>(Result.err(code, detail)); }
    static <T> Outcome<T> of(Result<T> r) { return new Outcome<>(r); }

    Outcome<T> refresh(long clanId) { refresh.add(clanId); return this; }
    Outcome<T> after(Runnable r) { after.add(r); return this; }
}
