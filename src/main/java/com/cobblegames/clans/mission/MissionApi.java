package com.cobblegames.clans.mission;

import com.cobblegames.clans.model.MissionType;

import java.util.UUID;

/**
 * Static facade for other mods on the same server (RiskersCobblegamesGyms, DawnDungeons glue...) that must not compile against RiskersClans: they
 * reach it by reflection ({@code Class.forName("com.cobblegames.clans.mission.MissionApi")}). Every method is a no-op when the node does not count
 * missions or the mod is absent. Call on the server thread; each call is O(1) and never blocks.
 */
public final class MissionApi {
    private MissionApi() {}

    /** Default Gyms values (design 6.3): 25 PtC for the challenger, 10 for the defending leader. */
    public static final long GYM_CHALLENGE_PTC = 25L;
    public static final long GYM_DEFENSE_PTC = 10L;

    private static volatile MissionEventSink sink;

    static void install(MissionEventSink s) { sink = s; }

    static void clear() { sink = null; }

    public static boolean active() { return sink != null; }

    /** A gym challenge finished: 1 point per distinct (challenger, leader) per week, never inside the same clan. */
    public static void gymChallenge(UUID challenger, UUID leader) {
        MissionEventSink s = sink;
        if (s instanceof LongAdderMissionSink ls) ls.recordGym(challenger, leader);   // PtC from mission_pool.json LIDERES (defaults 25 / 10)
    }

    /** Generic external source (command glue): amount is PtC, counted with the same caps as any event. */
    public static void contribute(UUID player, String missionType, long ptc, long dedupKey, String source) {
        MissionEventSink s = sink;
        if (s == null) return;
        try {
            s.recordExternal(player, MissionType.valueOf(missionType.trim().toUpperCase(java.util.Locale.ROOT)), ptc, dedupKey, source);
        } catch (IllegalArgumentException ignored) {
            // unknown mission type name
        }
    }
}
