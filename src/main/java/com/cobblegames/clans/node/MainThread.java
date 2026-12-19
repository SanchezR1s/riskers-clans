package com.cobblegames.clans.node;

import net.minecraft.server.MinecraftServer;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Bridge back to the server thread. All game-state mutation (teleports, items, messages, scoreboard) happens inside post().
 * Pattern for every command: db future -> MainThread.apply(future, onOk, onErr). Never call get() or join() on a future here.
 */
public final class MainThread {
    private static volatile MinecraftServer server;
    private MainThread() {}

    public static void init(MinecraftServer s) { server = s; }
    public static void clear() { server = null; }
    public static MinecraftServer server() { return server; }

    public static boolean isMain() {
        MinecraftServer s = server;
        return s != null && s.isOnThread();
    }

    public static void post(Runnable r) {
        MinecraftServer s = server;
        if (s != null) s.execute(r);
    }

    public static <T> void apply(CompletableFuture<T> f, Consumer<T> onOk, Consumer<Throwable> onErr) {
        f.whenComplete((v, e) -> post(() -> {
            if (e != null) onErr.accept(e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e);
            else onOk.accept(v);
        }));
    }

    /** Debug assertion used by the DB layer: JDBC on the server thread is a bug. */
    public static void assertNotMain(String what) {
        if (isMain()) throw new IllegalStateException(what + " must not run on the server thread");
    }
}
