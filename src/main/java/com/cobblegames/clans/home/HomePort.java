package com.cobblegames.clans.home;

import java.util.UUID;

/** What the warm-up engine needs from the game. Every method runs on the SERVER thread; {@link #later} only schedules. */
public interface HomePort {
    /** Position and health of an online player; null when offline. */
    record Sample(double x, double y, double z, String dimension, float health, int hurtTime, boolean alive) {}

    Sample sample(UUID player);

    boolean inBattle(UUID player);

    /** Chat line (key in the Spanish catalogue, kv = alternating placeholder and value). */
    void tell(UUID player, String key, Object... kv);

    /** Action-bar line (the countdown). */
    void actionBar(UUID player, String key, Object... kv);

    /** Teleports to the base. Returns null on success, else a catalogue key explaining why it was refused. */
    String teleport(UUID player, ClanHome home);

    long nowMs();

    /** Runs {@code r} on the server thread after about {@code delayMs}. Must not block or tick: a timer thread posts to the server. */
    void later(Runnable r, long delayMs);
}
