package com.cobblegames.clans.bank;

import java.time.Instant;
import java.time.ZoneId;

/** Pure spend planning (design 6.7). No clock, no IO. */
public final class BankMath {
    private BankMath() {}

    public record Split(long fromDep, long fromPrize) {}

    /**
     * Purchase: at least minDepSharePct of amount from dep, rest from prize. Prize money is spent as much as the rule allows (it is the
     * inert balance), so {@code fromPrize = min(bankPrize, amount - ceil(amount x pct / 100))} and dep covers the rest.
     * @return null when the bank cannot cover it under the rule (not enough total, or not enough bank_dep for the minimum share).
     */
    public static Split planPurchase(long amount, long bankDep, long bankPrize, int minDepSharePct) {
        if (amount < 0) return null;
        long dep = Math.max(0L, bankDep);
        long prize = Math.max(0L, bankPrize);
        if (amount == 0) return new Split(0L, 0L);
        if (amount > dep + prize) return null;
        int pct = Math.max(0, Math.min(100, minDepSharePct));
        long minDep = ceilPct(amount, pct);
        long fromPrize = Math.min(prize, amount - minDep);
        long fromDep = amount - fromPrize;
        if (fromDep > dep) return null;
        return new Split(fromDep, fromPrize);
    }

    /** ceil(amount x pct / 100) without overflow for any realistic amount. */
    static long ceilPct(long amount, int pct) {
        long whole = (amount / 100) * pct;
        long rest = (amount % 100) * pct;
        return whole + (rest + 99) / 100;
    }

    /** How much more bank is needed to afford {@code amount}: total shortage, or the bank_dep shortage when only the share fails. */
    public static long shortfall(long amount, long bankDep, long bankPrize, int minDepSharePct) {
        long total = Math.max(0L, bankDep) + Math.max(0L, bankPrize);
        if (amount > total) return amount - total;
        long minDep = ceilPct(amount, Math.max(0, Math.min(100, minDepSharePct)));
        return Math.max(0L, minDep - Math.max(0L, bankDep));
    }

    /** Epoch second of 00:00 (local time) of the day containing {@code nowEpoch}: the start of the per-day deposit cap window. */
    public static long dayStart(long nowEpoch, ZoneId zone) {
        return Instant.ofEpochSecond(nowEpoch).atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond();
    }

    /** True when |before - after| matches the debited amount (audit only; a mismatch never aborts, design 6.5). Unknown balances (-1) match. */
    public static boolean deltaMatches(long before, long after, long amount) {
        if (before < 0 || after < 0) return true;
        return before - after == amount;
    }
}
