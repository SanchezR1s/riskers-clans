package me.confuser.banmanager.common.api;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Test stub with the same signature as the real BanManager BmAPI.isMuted(UUID) (verified against BanManagerFabric-mc1.21.1). */
public final class BmAPI {
    public static final Set<UUID> MUTED = ConcurrentHashMap.newKeySet();
    public static boolean isMuted(UUID uuid) { return MUTED.contains(uuid); }
}
