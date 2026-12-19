package com.cobblegames.clans.sync;

import com.cobblegames.clans.config.ClansConfig;

import java.util.function.LongConsumer;

/** Registered when redis.enabled is false: every call is a no-op, so callers never null-check the notifier. */
public final class NoopRedisNotifier implements RedisNotifier {
    @Override public void publish(long clanId, long version) { }
    @Override public void start(ClansConfig cfg, LongConsumer onClanChanged) { }
    @Override public void close() { }
}
