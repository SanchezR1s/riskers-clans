package com.cobblegames.clans.bank;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.peer.EconomyResult;
import com.cobblegames.clans.util.SingleThread;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Impactor economy by reflection (optional peer, no compile dependency; semantics copied from Gyms' EconomyBridge). Every Impactor call
 * runs on ONE "RiskersClans-Economy" thread, so debits and credits are serialised and never touch the server tick.
 * <pre>
 * EconomyService.instance().currencies().currency(Key.key("impactor:dollars")) -> Currency
 * EconomyService.account(Currency, UUID).join() -> Account ; Account.withdraw/deposit(BigDecimal).successful() ; Account.balance()
 * </pre>
 * Result semantics (design 6.5):
 * <ul>
 *   <li>SUCCESS: Impactor's own result object says {@code successful()}. The balance before/after are recorded for the audit
 *       (a delta mismatch is flagged by the caller, never used to abort).</li>
 *   <li>FAILED: definite, nothing moved: Impactor refused (short balance, atomic check-and-debit) or the failure happened BEFORE
 *       the debit call (account/currency lookup, reflection).</li>
 *   <li>AMBIGUOUS: the debit call itself threw. Money may have moved; the caller must NEVER auto-abort.</li>
 * </ul>
 * Detecting the peer here is by {@code Class.forName}; the class must only be instantiated on nodes where economy is active
 * (PeerLoader), so display nodes never load it.
 */
public final class ImpactorEconomyPort implements EconomyPort {
    private static final String SERVICE = "net.impactdev.impactor.api.economy.EconomyService";
    private static final String CURRENCY = "net.impactdev.impactor.api.economy.currency.Currency";

    /** Must stay below PendingOps.ECONOMY_TIMEOUT_SECONDS: a task that starts after it is dropped, so a timed-out (AMBIGUOUS) op never moves money late. */
    private static final long DEADLINE_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
    private static final long ACCOUNT_WAIT_SECONDS = 10L;

    private final SingleThread exec = new SingleThread("RiskersClans-Economy");
    private final String currencyKey;
    private final boolean present;

    public ImpactorEconomyPort(String currencyKey) {
        this.currencyKey = currencyKey == null || currencyKey.isBlank() ? "impactor:dollars" : currencyKey;
        boolean ok;
        try {
            Class.forName(SERVICE);
            ok = true;
        } catch (Throwable t) {
            ok = false;
            ClansMod.LOGGER.warn("[RiskersClans] Impactor no esta: depositos y creacion de clanes desactivados en este nodo");
        }
        this.present = ok;
    }

    @Override public boolean available() { return present; }

    @Override
    public CompletableFuture<EconomyResult> withdraw(UUID player, long amount) {
        long deadline = System.nanoTime() + DEADLINE_NANOS;
        return exec.submit(() -> transact(player, amount, "withdraw", deadline));
    }

    @Override
    public CompletableFuture<EconomyResult> deposit(UUID player, long amount) {
        long deadline = System.nanoTime() + DEADLINE_NANOS;
        return exec.submit(() -> transact(player, amount, "deposit", deadline));
    }

    @Override
    public CompletableFuture<Long> balance(UUID player) {
        return exec.submit(() -> {
            try {
                return readBalance(account(player));
            } catch (Throwable t) {
                ClansMod.LOGGER.warn("[RiskersClans] economia: saldo de {} ilegible: {}", player, t.toString());
                return -1L;
            }
        });
    }

    public void close() { exec.close(); }

    // ------------------------------------------------------------------ economy thread only

    private EconomyResult transact(UUID player, long amount, String op, long deadlineNanos) {
        if (amount <= 0) return new EconomyResult(EconomyResult.Status.FAILED, -1L, -1L);
        if (System.nanoTime() - deadlineNanos > 0) {
            ClansMod.LOGGER.warn("[RiskersClans] economia: {} {} a {} descartado (llego tarde, la operacion ya expiro)", op, amount, player);
            return new EconomyResult(EconomyResult.Status.FAILED, -1L, -1L);
        }
        Object acc;
        Method m;
        long before;
        try {
            acc = account(player);
            m = findMethod(acc.getClass(), op, BigDecimal.class);
            before = readBalance(acc);
            if (System.nanoTime() - deadlineNanos > 0) throw new java.util.concurrent.TimeoutException("expirado antes de mover dinero");
        } catch (Throwable t) {
            // Nothing was debited yet: definite failure.
            ClansMod.LOGGER.error("[RiskersClans] economia: {} {} a {} no pudo prepararse: {}", op, amount, player, t.toString());
            return new EconomyResult(EconomyResult.Status.FAILED, -1L, -1L);
        }
        boolean ok;
        try {
            Object tx = m.invoke(acc, BigDecimal.valueOf(amount));
            ok = (Boolean) findMethod(tx.getClass(), "successful").invoke(tx);
        } catch (InvocationTargetException | IllegalAccessException | NoSuchMethodException | RuntimeException t) {
            // The call itself threw: money may or may not have moved.
            ClansMod.LOGGER.error("[RiskersClans] economia: {} {} a {} AMBIGUO: {}", op, amount, player, t.toString());
            return new EconomyResult(EconomyResult.Status.AMBIGUOUS, before, -1L);
        }
        long after = -1L;
        try { after = readBalance(acc); } catch (Throwable ignored) { /* audit only */ }
        if (!ok && "deposit".equals(op)) {
            ClansMod.LOGGER.error("[RiskersClans] economia: deposit {} a {} RECHAZADO por Impactor", amount, player);
        }
        return new EconomyResult(ok ? EconomyResult.Status.SUCCESS : EconomyResult.Status.FAILED, before, after);
    }

    private long readBalance(Object acc) throws Exception {
        BigDecimal b = (BigDecimal) findMethod(acc.getClass(), "balance").invoke(acc);
        return b.longValue();
    }

    private Object account(UUID player) throws Exception {
        Class<?> svcCls = Class.forName(SERVICE);
        Object svc = svcCls.getMethod("instance").invoke(null);
        Object currencies = svcCls.getMethod("currencies").invoke(svc);
        Object currency = null;
        try {
            Class<?> keyCls = Class.forName("net.kyori.adventure.key.Key");
            Object key = keyCls.getMethod("key", String.class).invoke(null, currencyKey);
            Optional<?> o = (Optional<?>) findMethod(currencies.getClass(), "currency", keyCls).invoke(currencies, key);
            currency = o.orElse(null);
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] economia: moneda '{}' ilegible ({}), uso la principal", currencyKey, t.toString());
        }
        if (currency == null) currency = findMethod(currencies.getClass(), "primary").invoke(currencies);
        Class<?> curCls = Class.forName(CURRENCY);
        // Bounded wait on the dedicated economy thread (never the server or DB thread): a stuck Impactor future must not wedge the queue.
        CompletableFuture<?> f = (CompletableFuture<?>) svcCls.getMethod("account", curCls, UUID.class).invoke(svc, currency, player);
        return f.get(ACCOUNT_WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Public-interface method lookup (implementation classes may be package-private). */
    private static Method findMethod(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> i : allInterfaces(c)) {
            try { return i.getMethod(name, params); } catch (NoSuchMethodException ignored) { /* next */ }
        }
        Method m = c.getMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    private static List<Class<?>> allInterfaces(Class<?> c) {
        List<Class<?>> out = new ArrayList<>();
        ArrayDeque<Class<?>> q = new ArrayDeque<>();
        for (Class<?> k = c; k != null; k = k.getSuperclass()) q.addAll(List.of(k.getInterfaces()));
        while (!q.isEmpty()) {
            Class<?> i = q.poll();
            if (out.contains(i)) continue;
            out.add(i);
            q.addAll(List.of(i.getInterfaces()));
        }
        return out;
    }
}
