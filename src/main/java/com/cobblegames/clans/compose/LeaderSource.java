package com.cobblegames.clans.compose;

import java.util.UUID;

/** Pull view of the Gyms leader state ({@link GymsView} in production). Safe from any thread, no I/O. */
public interface LeaderSource {
    /** True when Gyms answers authoritatively (also true when Gyms is absent). False = Gyms is present but has not built its snapshot yet. */
    boolean ready();

    /** MiniMessage leader nickname, or null when the player leads nothing. {@code name} null = use the name Gyms stored (offline players). */
    String leaderNickname(UUID player, String name);

    /** True when a plain nickname carries a current or retired gym badge. */
    boolean recognizes(String plain);

    /**
     * True when Gyms failed to start this run and only publishes a placeholder snapshot: the empty leader list then means «Gyms down», not
     * «nobody leads». The composer leaves players it already wrote for untouched and refuses the rollback scrub.
     */
    default boolean inactive() { return false; }

    /**
     * True when the Gyms mod is loaded but is an older jar without {@code LeaderBadgeApi} (1.8.2): it keeps writing leader nicknames itself,
     * but only ones that carry a private-use badge glyph. The composer then acts ONLY on nicknames without such a glyph (clan tags it wrote).
     */
    default boolean legacyJar() { return false; }
}
