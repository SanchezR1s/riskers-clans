package com.cobblegames.clans.command;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.Notice;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.NodeMode;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.LastSeenWriter;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * JOIN / DISCONNECT fabric events. Join NEVER waits for the database: LastSeenWriter only does an O(1) throttle check on this thread and queues
 * the write; unread notices are fetched by one async transaction and shown from MainThread.post. All services are resolved lazily because the
 * events are registered at mod init, before the DB thread has finished booting.
 */
public final class DefaultLoginHooks implements LoginHooks {
    private final Supplier<ServiceRegistry> services;
    private final ConcurrentHashMap<UUID, Long> joinedAtMs = new ConcurrentHashMap<>();

    public DefaultLoginHooks(Supplier<ServiceRegistry> services) { this.services = services; }

    @Override
    public void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onQuit(handler.getPlayer()));
    }

    private void onJoin(ServerPlayerEntity p) {
        try {
            UUID u = p.getUuid();
            joinedAtMs.put(u, System.currentTimeMillis());
            ServiceRegistry r = services.get();
            r.find(com.cobblegames.clans.chat.ClanChatService.class).ifPresent(c -> c.onJoin(u));   // restores the /cc mode (async Redis read)
            r.find(com.cobblegames.clans.compose.RankTagGate.class).ifPresent(g -> g.onJoin(u));   // before the composer: its sweep reads the gate
            r.find(com.cobblegames.clans.compose.NicknameComposerService.class).ifPresent(c -> c.onJoin(u, p.getGameProfile().getName()));
            r.find(LastSeenWriter.class).ifPresent(w -> w.onJoin(u, p.getGameProfile().getName(), u.version() == 4));
            // only writer nodes can mark notices as read (display nodes have no UPDATE grant on clan_notices)
            if (ClansMod.config() == null || ClansMod.config().current().nodeMode != NodeMode.FULL) return;
            Database db = r.find(Database.class).orElse(null);
            Daos daos = r.find(Daos.class).orElse(null);
            if (db == null || daos == null) return;
            // Deliver first, mark read after: a player who disconnects or switches server before the message is sent keeps the notices.
            db.read(tx -> daos.social().unreadNotices(tx, u)).whenComplete((list, e) -> {
                if (e != null || list == null || list.isEmpty()) return;
                MainThread.post(() -> {
                    var server = MainThread.server();
                    ServerPlayerEntity again = server == null ? null : server.getPlayerManager().getPlayer(u);
                    if (again == null) return;
                    for (Notice n : list) again.sendMessage(Text.literal(n.text()).formatted(Formatting.YELLOW), false);
                    List<Long> ids = new java.util.ArrayList<>();
                    for (Notice n : list) ids.add(n.id());
                    db.tx(tx -> daos.social().markNoticesReadByIds(tx, u, ids, tx.now())).exceptionally(ex -> {
                        ClansMod.LOGGER.debug("[RiskersClans] marcar avisos leidos: {}", ex.toString());
                        return 0;
                    });
                });
            });
        } catch (RuntimeException e) {
            ClansMod.LOGGER.debug("[RiskersClans] login hook: {}", e.toString());
        }
    }

    /** SERVER_STOPPING: close every open session before the runtime stops (disconnects fire after the runtime is gone). */
    public void flushOnlinePlayers(net.minecraft.server.MinecraftServer server) {
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) onQuit(p);
    }

    private void onQuit(ServerPlayerEntity p) {
        try {
            UUID u = p.getUuid();
            Long at = joinedAtMs.remove(u);
            long seconds = at == null ? 0L : Math.max(0L, (System.currentTimeMillis() - at) / 1000L);
            services.get().find(com.cobblegames.clans.compose.NicknameComposerService.class).ifPresent(c -> c.onQuit(u));
            services.get().find(com.cobblegames.clans.chat.ClanChatService.class).ifPresent(c -> c.onQuit(u));
            services.get().find(com.cobblegames.clans.compose.RankTagGate.class).ifPresent(g -> g.onQuit(u));
            services.get().find(LastSeenWriter.class).ifPresent(w -> w.onQuit(u, seconds));
            services.get().find(com.cobblegames.clans.tag.TagDrafts.class).ifPresent(d -> d.clear(u));
        } catch (RuntimeException e) {
            ClansMod.LOGGER.debug("[RiskersClans] quit hook: {}", e.toString());
        }
    }
}
