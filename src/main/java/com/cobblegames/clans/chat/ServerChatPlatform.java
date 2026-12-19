package com.cobblegames.clans.chat;

import com.cobblegames.clans.command.PermissionNodes;
import com.cobblegames.clans.node.MainThread;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.UUID;

/** Production platform: the Minecraft server through {@link MainThread}. */
public final class ServerChatPlatform implements ChatPlatform {
    private static ServerPlayerEntity player(UUID u) {
        MinecraftServer s = MainThread.server();
        return s == null ? null : s.getPlayerManager().getPlayer(u);
    }

    @Override public void post(Runnable r) { MainThread.post(r); }
    @Override public boolean online(UUID u) { return player(u) != null; }

    @Override
    public java.util.Collection<UUID> onlinePlayers() {
        MinecraftServer s = MainThread.server();
        if (s == null) return java.util.List.of();
        java.util.List<UUID> l = new java.util.ArrayList<>();
        for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) l.add(p.getUuid());
        return l;
    }

    @Override
    public void send(UUID u, Text text) {
        ServerPlayerEntity p = player(u);
        if (p != null) p.sendMessage(text, false);
    }

    @Override
    public boolean canFormat(UUID u) {
        ServerPlayerEntity p = player(u);
        return p != null && PermissionNodes.chatFormat(p);
    }

    @Override
    public boolean canSpy(UUID u) {
        ServerPlayerEntity p = player(u);
        return p != null && PermissionNodes.chatSpy(p);
    }

    @Override public long nowMs() { return System.currentTimeMillis(); }
}
