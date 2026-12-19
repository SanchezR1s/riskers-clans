package com.cobblegames.clans.chat;

import com.cobblegames.clans.config.ClansConfig;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Cross-server transport of the clan chat (Redis pub/sub on {@code <redis.channel>:chat}) plus the per-player toggle key. Every method returns at
 * once: the work runs on the Redis threads. Callbacks run on a Redis thread, never on the server thread.
 */
public interface ChatBus {
    /** True when this node is configured to talk to Redis at all (redis.enabled). */
    boolean enabled();
    /** True while the SUBSCRIBER socket is up (diagnostics only: the publisher has its own connection, so sending does not depend on it). */
    boolean connected();
    void start(ClansConfig cfg, Consumer<ClanChatMessage> onMessage);
    /** Fire and forget; {@code onFail} runs when the message could not be handed to Redis. */
    void publish(ClanChatMessage m, Runnable onFail);
    /** @param clanId stored as the value when {@code on} (the mode is restored only for that clan). An "off" is never dropped: it is retried. */
    void saveToggle(UUID player, long clanId, boolean on, long ttlSeconds);
    /** @param cb the clan id Redis remembers the player in clan-chat mode for; null when none or on any error. */
    void loadToggle(UUID player, Consumer<Long> cb);
    void close();
}
