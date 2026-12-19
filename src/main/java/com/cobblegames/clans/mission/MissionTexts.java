package com.cobblegames.clans.mission;

import com.cobblegames.clans.model.MissionType;

import java.util.Locale;

/**
 * Player-facing mission names and descriptions (mission_pool.json label / description, C6). Static volatile arrays published by the pool swap, so
 * placeholders and commands (any thread) do one volatile read and an array index, no IO. Default name = "Gran meta" style of the enum name.
 */
public final class MissionTexts {
    private MissionTexts() {}

    private record Texts(String[] labels, String[] descriptions) {}

    private static volatile Texts live = new Texts(new String[MissionType.values().length], new String[MissionType.values().length]);

    static void publish(String[] labels, String[] descriptions) { live = new Texts(labels, descriptions); }

    /** Test hook. */
    public static void reset() { publish(new String[MissionType.values().length], new String[MissionType.values().length]); }

    public static String label(MissionType t) {
        String l = live.labels()[t.ordinal()];
        return l == null || l.isEmpty() ? pretty(t.name()) : l;
    }

    /**
     * mission_pool.json description, else the message key {@code mission.desc.<TIPO>} (jar texts_es.json, owner overlay messages_es.json),
     * else empty. {pts} = points per unit of this week's row (0.1.3: players asked what each mission counts).
     */
    public static String description(MissionType t, int pointsPerUnit) {
        String d = live.descriptions()[t.ordinal()];
        if (d == null || d.isEmpty()) {
            // 0.1.6: the Lideres wording that promises a score is only true once Gyms 1.8.3.2 reports battles (clan_settings lideresHookLive)
            String key = "mission.desc." + t.name() + (t == MissionType.LIDERES && com.cobblegames.clans.xp.LiveXpState.lideresHookLive() ? ".gym" : "");
            d = com.cobblegames.clans.membership.MembershipMessages.word(key, "");
            if (d.isEmpty() && key.endsWith(".gym")) d = com.cobblegames.clans.membership.MembershipMessages.word("mission.desc." + t.name(), "");
        }
        return d.replace("{pts}", String.valueOf(pointsPerUnit));
    }

    static String pretty(String enumName) {
        String s = enumName.toLowerCase(Locale.ROOT).replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
