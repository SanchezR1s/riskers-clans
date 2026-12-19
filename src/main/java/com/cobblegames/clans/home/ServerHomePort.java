package com.cobblegames.clans.home;

import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.node.MainThread;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** {@link HomePort} over the real server. One daemon timer thread that only posts back to the server thread (see {@link HomeTeleports}). */
public final class ServerHomePort implements HomePort {
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "RiskersClans-HomeTimer");
        t.setDaemon(true);
        return t;
    });

    // Cobblemon is reached by reflection (display nodes and test rigs may not have it)
    private static volatile boolean battleLookupDone;
    private static volatile Object registry;
    private static volatile Method battleOfPlayer;

    public void close() { timer.shutdownNow(); }

    private static ServerPlayerEntity player(UUID id) {
        MinecraftServer s = MainThread.server();
        return s == null ? null : s.getPlayerManager().getPlayer(id);
    }

    @Override
    public Sample sample(UUID id) {
        ServerPlayerEntity p = player(id);
        if (p == null || p.isRemoved()) return null;
        return new Sample(p.getX(), p.getY(), p.getZ(), p.getServerWorld().getRegistryKey().getValue().toString(), p.getHealth(), p.hurtTime, p.isAlive());
    }

    @Override
    public boolean inBattle(UUID id) { return inCobblemonBattle(id); }

    /** True while the player takes part in a Cobblemon battle. Unknown API or no Cobblemon = false. */
    public static boolean inCobblemonBattle(UUID id) {
        if (!battleLookupDone) {
            synchronized (ServerHomePort.class) {
                if (!battleLookupDone) {
                    try {
                        Class<?> c = Class.forName("com.cobblemon.mod.common.battles.BattleRegistry");
                        Method m = c.getMethod("getBattleByParticipatingPlayerId", UUID.class);
                        Object inst = java.lang.reflect.Modifier.isStatic(m.getModifiers()) ? null : c.getField("INSTANCE").get(null);
                        battleOfPlayer = m;
                        registry = inst;
                    } catch (Throwable t) {
                        battleOfPlayer = null;
                    }
                    battleLookupDone = true;
                }
            }
        }
        Method m = battleOfPlayer;
        if (m == null) return false;
        try {
            return m.invoke(registry, id) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void tell(UUID id, String key, Object... kv) {
        ServerPlayerEntity p = player(id);
        if (p != null) p.sendMessage(MembershipMessages.text(key, kv), false);
    }

    @Override
    public void actionBar(UUID id, String key, Object... kv) {
        ServerPlayerEntity p = player(id);
        if (p != null) p.sendMessage(MembershipMessages.text(key, kv), true);
    }

    @Override
    public String teleport(UUID id, ClanHome h) {
        ServerPlayerEntity p = player(id);
        MinecraftServer s = MainThread.server();
        if (p == null || s == null) return "home.err.offline";
        Identifier dim = Identifier.tryParse(h.dimension());
        ServerWorld w = dim == null ? null : s.getWorld(RegistryKey.of(RegistryKeys.WORLD, dim));
        if (w == null) return "home.err.dimension_gone";
        BlockPos feet = new BlockPos(h.x(), h.y(), h.z());
        if (w.getChunkManager().isChunkLoaded(feet.getX() >> 4, feet.getZ() >> 4) && !standable(w, feet)) return "home.err.obstructed";
        p.teleport(w, h.x() + 0.5, h.y(), h.z() + 0.5, h.yaw(), h.pitch());
        return null;
    }

    /** Feet and head free of solid blocks and not in lava (only checked when the chunk is already loaded: never loads a chunk to look). */
    static boolean standable(ServerWorld w, BlockPos feet) {
        for (BlockPos pos : new BlockPos[] {feet, feet.up()}) {
            var st = w.getBlockState(pos);
            if (!st.getCollisionShape(w, pos).isEmpty()) return false;
            if (st.getFluidState().isIn(FluidTags.LAVA)) return false;
        }
        return true;
    }

    @Override public long nowMs() { return System.currentTimeMillis(); }

    @Override
    public void later(Runnable r, long delayMs) {
        try {
            timer.schedule(() -> MainThread.post(r), delayMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // shutting down
        }
    }
}
