package com.cobblegames.clans.chat;

import net.minecraft.text.Text;

import java.util.UUID;

/** What the chat service needs from the running server. All methods are called on the server thread except {@link #post}. */
public interface ChatPlatform {
    /** Runs on the server thread (callable from any thread). */
    void post(Runnable r);
    boolean online(UUID player);
    /** Everyone online on this node (server thread). */
    java.util.Collection<UUID> onlinePlayers();
    /** Sends a chat line to the player if online here; otherwise nothing. */
    void send(UUID player, Text text);
    boolean canFormat(UUID player);
    boolean canSpy(UUID player);
    long nowMs();
}
