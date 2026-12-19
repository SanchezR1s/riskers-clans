package com.cobblegames.clans.tag;

/**
 * Pure tier/grace rules (design 5.3). Time is epoch seconds (DB time).
 * <ul>
 *   <li>Leader changed: no inherited grace. leader_tier and effective rank tier are the new leader's real tier; the grace column is set to
 *       {@code now} (a non-zero, already expired marker meaning "grace consumed") so a later pass never starts a fresh grace.</li>
 *   <li>Rank still covers the selection: grace cleared, selected_by_rank follows the current rank.</li>
 *   <li>Rank lapsed (same leader): 7-day grace starts once, the selection keeps rendering at the rank it was made under; afterwards it
 *       degrades (selection kept, render substituted).</li>
 * </ul>
 */
public final class TierMath {
    private TierMath() {}

    public static final long GRACE_SECONDS = 7L * 24 * 3600;

    /** The leader's paid-rank step: tier 1 and an empty key = no paid rank / cracked. */
    public record RankInfo(int tier, String key) {
        public static final RankInfo NONE = new RankInfo(1, "");
    }

    /**
     * @param leaderTier    value for clans.leader_tier (the leader's REAL current rank tier)
     * @param graceUntil    value for clans.tier_grace_until (0 = none, <= now and non-zero = expired/consumed)
     * @param selectedByRank value for clans.selected_by_rank
     * @param effectiveRankTier rank tier to render with (may exceed leaderTier during grace)
     */
    public record Resolution(int leaderTier, long graceUntil, String selectedByRank, int effectiveRankTier) {}

    public static Resolution resolve(long now, int requiredTier, RankInfo rank, boolean leaderChanged,
                                     long prevGrace, String prevSelectedByRank, TagCatalog cat) {
        return resolve(now, requiredTier, rank, leaderChanged, prevGrace, prevSelectedByRank, cat, com.cobblegames.clans.config.LiveRules.get().tierGraceS());
    }

    public static Resolution resolve(long now, int requiredTier, RankInfo rank, boolean leaderChanged,
                                     long prevGrace, String prevSelectedByRank, TagCatalog cat, long graceSeconds) {
        String prevSel = prevSelectedByRank == null ? "" : prevSelectedByRank;
        if (leaderChanged) {
            return new Resolution(rank.tier(), Math.max(1L, now), rank.key(), rank.tier());
        }
        if (rank.tier() >= requiredTier) {
            return new Resolution(rank.tier(), 0L, rank.key(), rank.tier());
        }
        int held = cat.tierOfRank(prevSel);
        if (prevGrace > now) { // grace running
            return new Resolution(rank.tier(), prevGrace, prevSel, Math.max(rank.tier(), held));
        }
        if (prevGrace == 0L && !prevSel.isEmpty() && held >= requiredTier) { // first lapse: start the grace
            return new Resolution(rank.tier(), now + graceSeconds, prevSel, Math.max(rank.tier(), held));
        }
        // grace already consumed, or the selection was never backed by a rank: degrade now
        return new Resolution(rank.tier(), prevGrace == 0L ? Math.max(1L, now) : prevGrace, prevSel, rank.tier());
    }
}
