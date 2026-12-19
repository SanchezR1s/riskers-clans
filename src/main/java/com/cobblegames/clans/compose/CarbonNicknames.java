package com.cobblegames.clans.compose;

import com.cobblegames.clans.ClansMod;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Carbon nickname writer by reflection (no compile dependency).
 * CarbonChatProvider.carbonChat().userManager().user(UUID) returns a future; CarbonPlayer.nickname()/nickname(Component).
 * Stateless: ownership (what we may clear) is decided by {@link NicknameComposerService}, this class only does the compare-and-set.
 */
public final class CarbonNicknames implements NicknameSink {
    private Boolean available;

    @Override
    public synchronized boolean available() {
        if (available == null) {
            try {
                Class.forName("net.draycia.carbon.api.CarbonChatProvider");
                Class.forName("net.kyori.adventure.text.minimessage.MiniMessage");
                available = true;
            } catch (Throwable t) {
                available = false;
            }
        }
        return available;
    }

    private static Object users() throws Exception {
        Class<?> prov = Class.forName("net.draycia.carbon.api.CarbonChatProvider");
        Object carbon = prov.getMethod("carbonChat").invoke(null);
        return find(carbon.getClass(), "userManager").invoke(carbon);
    }

    @Override
    public CompletableFuture<Outcome> write(UUID player, String desiredMm, java.util.Collection<String> writtenMm,
                                            java.util.function.Predicate<String> recognizesPlain) {
        return runCas(player, user -> {
            Class<?> componentCls = Class.forName("net.kyori.adventure.text.Component");
            Object current = find(user.getClass(), "nickname").invoke(user);
            Object mm = Class.forName("net.kyori.adventure.text.minimessage.MiniMessage").getMethod("miniMessage").invoke(null);
            Object comp = desiredMm == null ? null : find(mm.getClass(), "deserialize", Object.class).invoke(mm, desiredMm);
            if (current == null) {
                if (comp == null) return Outcome.UNCHANGED;
            } else {
                if (comp != null && sameStyled(mm, componentCls, current, comp)) return Outcome.UNCHANGED;
                // overwrite/clear only what is ours: a string we wrote, or a nickname carrying a gym glyph (PUA, players cannot type it)
                boolean ours = recognizesPlain.test(plain(current));
                if (!ours && writtenMm != null) {
                    for (String r : writtenMm) {
                        if (r == null) continue;
                        Object rc = find(mm.getClass(), "deserialize", Object.class).invoke(mm, r);
                        if (sameStyled(mm, componentCls, current, rc) || plain(current).equals(plain(rc))) { ours = true; break; }
                    }
                }
                if (!ours) return Outcome.NOT_OWNED;
            }
            find(user.getClass(), "nickname", componentCls).invoke(user, comp);
            return comp == null ? Outcome.CLEARED : Outcome.WROTE;
        });
    }

    @Override
    public void persist(UUID player) {
        run(player, user -> { persist(user); return Outcome.UNCHANGED; });
    }

    private static final java.util.concurrent.ExecutorService SAVER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RiskersClans-CarbonSave");
        t.setDaemon(true);
        return t;
    });

    /**
     * Read-check-set as ONE step on the server thread (in-memory Carbon state only, no I/O), so a /nickname or another mod's write cannot land
     * between our read and our set. The save to disk happens afterwards on a private thread. Without a server (tests) it runs inline.
     */
    private CompletableFuture<Outcome> runCas(UUID player, UserOp op) {
        CompletableFuture<Outcome> out = new CompletableFuture<>();
        CompletableFuture<Outcome> loaded = run(player, user -> {
            Runnable cas = () -> {
                Outcome o;
                try {
                    o = op.apply(user);
                } catch (Throwable t) {
                    ClansMod.LOGGER.warn("[RiskersClans] Carbon: apodo de {} no aplicado: {}", player, t.toString());
                    out.complete(Outcome.FAILED);
                    return;
                }
                if (o != Outcome.WROTE && o != Outcome.CLEARED) { out.complete(o); return; }
                try {
                    SAVER.execute(() -> {
                        try { persist(user); } finally { out.complete(o); }
                    });
                } catch (RuntimeException e) {
                    out.complete(o);
                }
            };
            if (com.cobblegames.clans.node.MainThread.server() == null || com.cobblegames.clans.node.MainThread.isMain()) cas.run();
            else com.cobblegames.clans.node.MainThread.post(cas);
            return Outcome.UNCHANGED;   // ignored: the real outcome completes `out`
        });
        loaded.whenComplete((o, e) -> { if (e != null || o == Outcome.FAILED) out.complete(Outcome.FAILED); });   // user did not load
        return out;
    }

    private interface UserOp { Outcome apply(Object user) throws Exception; }

    private CompletableFuture<Outcome> run(UUID player, UserOp op) {
        CompletableFuture<Outcome> out = new CompletableFuture<>();
        if (!available()) { out.complete(Outcome.FAILED); return out; }
        CompletableFuture<?> f;
        try {
            f = (CompletableFuture<?>) find(users().getClass(), "user", UUID.class).invoke(users(), player);
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] Carbon: usuario {} ilegible: {}", player, t.toString());
            out.complete(Outcome.FAILED);
            return out;
        }
        f.whenComplete((user, err) -> {
            if (err != null || user == null) {
                ClansMod.LOGGER.debug("[RiskersClans] Carbon: usuario {} no cargo: {}", player, err == null ? "null" : err.toString());
                out.complete(Outcome.FAILED);
                return;
            }
            try {
                out.complete(op.apply(user));
            } catch (Throwable t) {
                ClansMod.LOGGER.warn("[RiskersClans] Carbon: apodo de {} no aplicado: {}", player, t.toString());
                out.complete(Outcome.FAILED);
            }
        });
        return out;
    }

    private static volatile boolean warnedNoSave;

    /** Offline users are not saved on logout: ask the manager to persist (best effort, method names differ between Carbon builds). */
    private static void persist(Object user) {
        try {
            Object users = users();
            for (String name : new String[]{"saveAsync", "savePlayer", "save"}) {
                for (Method m : users.getClass().getMethods()) {
                    if (!m.getName().equals(name) || m.getParameterCount() != 1 || !m.getParameterTypes()[0].isInstance(user)) continue;
                    try {
                        m.invoke(users, user);
                        return;
                    } catch (Throwable ignored) { /* try the next */ }
                }
            }
        } catch (Throwable ignored) { /* fall through to the warning */ }
        if (!warnedNoSave) {
            warnedNoSave = true;
            ClansMod.LOGGER.warn("[RiskersClans] Carbon: no se encontro un metodo para guardar usuarios; el cambio de un jugador desconectado puede perderse");
        }
    }

    private static boolean sameStyled(Object mm, Class<?> componentCls, Object a, Object b) {
        try {
            Method compact = componentCls.getMethod("compact");
            Method ser = find(mm.getClass(), "serialize", Object.class);
            Object sa = ser.invoke(mm, compact.invoke(a));
            Object sb = ser.invoke(mm, compact.invoke(b));
            return sa != null && sa.equals(sb);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String plain(Object component) throws Exception {
        Class<?> ser = Class.forName("net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer");
        Object s = ser.getMethod("plainText").invoke(null);
        return (String) find(s.getClass(), "serialize", Object.class).invoke(s, component);
    }

    private static Method find(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException {
        List<Class<?>> types = new ArrayList<>(interfaces(c));
        types.add(c);
        for (Class<?> i : types) {
            for (Method m : i.getMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != params.length) continue;
                boolean ok = true;
                for (int k = 0; k < params.length; k++) {
                    if (params[k] != Object.class && !m.getParameterTypes()[k].equals(params[k])) ok = false;
                }
                if (ok) {
                    if (i == c) m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(c.getName() + "." + name);
    }

    private static List<Class<?>> interfaces(Class<?> c) {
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
