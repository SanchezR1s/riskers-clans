package com.cobblegames.clans.xp;

import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Node-local, lock-free view of the live-XP state for the server thread and text rendering: whether the mode is effective (flag AND version gate),
 * why not, and the XP credited live this week per clan as last seen by this node. Written on the DB thread only; read anywhere.
 */
public final class LiveXpState {
    private LiveXpState() {}

    private static volatile boolean effective;
    private static volatile String reason = "";
    private static volatile Map<Long, Long> liveByClan = Map.of();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile boolean lideresHookLive;

    public static boolean effective() { return effective; }
    public static boolean lideresHookLive() { return lideresHookLive; }
    public static void setLideresHookLive(boolean b) { lideresHookLive = b; }
    public static String reason() { return reason; }
    /** XP credited live this week for the clan, 0 when unknown. */
    public static long liveWeek(long clanId) { return liveByClan.getOrDefault(clanId, 0L); }

    /** Called when {@link #effective()} flips (DB thread). */
    public static void onChange(Runnable r) { LISTENERS.add(r); }

    public static void set(boolean eff, String why) {
        boolean flipped = eff != effective;
        reason = why == null ? "" : why;
        effective = eff;
        if (flipped) for (Runnable r : LISTENERS) { try { r.run(); } catch (RuntimeException ignored) { /* a listener must not break the others */ } }
    }

    public static void setLiveByClan(Map<Long, Long> m) { liveByClan = Map.copyOf(m); }

    /** Test hook. */
    public static void reset() {
        effective = false;
        reason = "";
        liveByClan = Map.of();
        lideresHookLive = false;
        LISTENERS.clear();
    }
}
