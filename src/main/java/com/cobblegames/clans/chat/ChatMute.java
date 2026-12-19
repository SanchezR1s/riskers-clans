package com.cobblegames.clans.chat;

import com.cobblegames.clans.ClansMod;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Is the player muted on THIS backend? The fleet mutes with BanManager (Fabric), one local H2 per backend; Carbon's own mute commands are
 * disabled. {@code BmAPI.isMuted(UUID)} is a ConcurrentHashMap lookup in BanManager's mute cache (verified in the 10-28 bytecode of
 * BanManagerFabric-mc1.21.1: BmAPI.isMuted -> PlayerMuteStorage.isMuted -> mutes.get(uuid) != null), so it is safe on the server thread.
 * Reached by reflection: without BanManager nobody is muted. A mute on another backend is NOT visible here (separate stores).
 */
public interface ChatMute {
    boolean muted(UUID player);

    ChatMute NONE = u -> false;

    static ChatMute detect() { return new BanManagerMute(); }

    final class BanManagerMute implements ChatMute {
        private volatile Method isMuted;
        private volatile boolean missing;
        private volatile boolean warned;

        @Override
        public boolean muted(UUID player) {
            if (missing) return false;
            try {
                Method m = isMuted;
                if (m == null) {
                    m = Class.forName("me.confuser.banmanager.common.api.BmAPI").getMethod("isMuted", UUID.class);
                    isMuted = m;
                }
                return Boolean.TRUE.equals(m.invoke(null, player));
            } catch (ClassNotFoundException | NoSuchMethodException e) {
                missing = true;
                ClansMod.LOGGER.info("[RiskersClans] chat de clan: BanManager no encontrado, los mutes no se comprueban ({})", e.toString());
                return false;
            } catch (Throwable t) {
                // BanManager not initialised yet (getInstance null) or a changed API: fail open, once in the log
                if (!warned) {
                    warned = true;
                    ClansMod.LOGGER.warn("[RiskersClans] chat de clan: no se pudo consultar BanManager (se permite): {}", t.toString());
                }
                return false;
            }
        }
    }
}
