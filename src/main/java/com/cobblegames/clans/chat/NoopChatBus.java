package com.cobblegames.clans.chat;

import com.cobblegames.clans.config.ClansConfig;

import java.util.UUID;
import java.util.function.Consumer;

/** redis.enabled=false: single-node chat. The toggle lives in memory only (lost on restart / server hop). */
public final class NoopChatBus implements ChatBus {
    @Override public boolean enabled() { return false; }
    @Override public boolean connected() { return false; }
    @Override public void start(ClansConfig cfg, Consumer<ClanChatMessage> onMessage) { }
    @Override public void publish(ClanChatMessage m, Runnable onFail) { }
    @Override public void saveToggle(UUID player, long clanId, boolean on, long ttlSeconds) { }
    @Override public void loadToggle(UUID player, Consumer<Long> cb) { cb.accept(null); }
    @Override public void close() { }
}
