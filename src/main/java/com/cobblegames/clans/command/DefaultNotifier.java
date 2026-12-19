package com.cobblegames.clans.command;

import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.sync.SnapshotHolder;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;
import java.util.UUID;

/**
 * Node-local delivery on the server thread (MainThread.post). Resolves clan members from the snapshot, so it never touches the database.
 * A player online on ANOTHER node is not reached live; the notice stored in clan_notices is shown at their next login.
 */
public final class DefaultNotifier implements Notifier {
    private final SnapshotHolder snapshot;

    public DefaultNotifier(SnapshotHolder snapshot) { this.snapshot = snapshot; }

    @Override
    public void toPlayer(UUID player, Text text) {
        MainThread.post(() -> {
            MinecraftServer s = MainThread.server();
            if (s == null) return;
            ServerPlayerEntity p = s.getPlayerManager().getPlayer(player);
            if (p != null) p.sendMessage(text, false);
        });
    }

    @Override
    public void toClan(long clanId, Text text) {
        ClanView v = snapshot.get().clans().get(clanId);
        if (v == null) return;
        List<UUID> members = v.memberUuids();
        MainThread.post(() -> {
            MinecraftServer s = MainThread.server();
            if (s == null) return;
            for (UUID u : members) {
                ServerPlayerEntity p = s.getPlayerManager().getPlayer(u);
                if (p != null) p.sendMessage(text, false);
            }
        });
    }

    @Override
    public void toStaff(Text text) {
        MainThread.post(() -> {
            MinecraftServer s = MainThread.server();
            if (s == null) return;
            for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) {
                if (PermissionNodes.admin(p)) p.sendMessage(text, false);
            }
        });
    }

    @Override
    public void broadcast(Text text) {
        MainThread.post(() -> {
            MinecraftServer s = MainThread.server();
            if (s != null) s.getPlayerManager().broadcast(text, false);
        });
    }
}
