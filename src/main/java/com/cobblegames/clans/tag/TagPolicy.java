package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Unlock rules (design 5.3 / 7.2). An item is usable when clan level >= item.minLevel AND leader rank tier >= item.minTier.
 * Pure and static. "Rank tier" is the leader's paid-rank step: 1 = no paid rank (cracked or unranked), 2 = Aprendiz+, 3 = Elite+,
 * 4 = Maestro+, 5 = Leyenda+. The EFFECTIVE tier handed to {@link TagRenderer} is {@link #effectiveTier(int, int)}.
 */
public final class TagPolicy {
    private TagPolicy() {}

    public static final int MAX_TIER = 5;
    public static final String DEFAULT_COLOR = "white", DEFAULT_BRACKET = "square";
    public static final String KIND_COLOR = "color", KIND_BRACKET = "bracket", KIND_EMOJI = "emoji", KIND_EFFECT = "effect", KIND_CUSTOM = "custom";

    /** Highest tier a clan level can reach: T0 L1, T1 L2, T2 L3, T3 L4, T4/T5 L5 (design table 7.2). */
    public static int levelTier(int level) {
        return com.cobblegames.clans.config.LiveRules.levelTier(level);
    }

    public static int effectiveTier(int clanLevel, int leaderRankTier) {
        return Math.max(0, Math.min(levelTier(clanLevel), leaderRankTier));
    }

    /** Spanish label of the minimum rank for a tier (tier 0/1 need no rank). */
    public static String rankLabel(int tier) {
        String fallback = switch (tier) {
            case 2 -> "Aprendiz";
            case 3 -> "Elite";
            case 4 -> "Maestro";
            case 5 -> "Leyenda";
            default -> "";
        };
        return com.cobblegames.clans.membership.MembershipMessages.word("tag.rank." + tier, fallback);
    }

    /** Empty when unlocked, otherwise the exact Spanish reason ("Requiere nivel 4 de clan y rango Elite del líder"). */
    public static Optional<String> lockReason(TagCatalog.Item item, int clanLevel, int leaderRankTier) {
        boolean lowLevel = clanLevel < item.minLevel();
        boolean lowRank = leaderRankTier < item.minTier();
        if (!lowLevel && !lowRank) return Optional.empty();
        String key = lowLevel && lowRank ? "tag.lock.both" : lowLevel ? "tag.lock.level" : "tag.lock.rank";
        return Optional.of(com.cobblegames.clans.membership.MembershipMessages.line(key, "nivel", item.minLevel(), "rango", rankLabel(item.minTier())));
    }

    public static boolean isAllowed(TagCatalog.Item item, int clanLevel, int leaderRankTier) {
        return lockReason(item, clanLevel, leaderRankTier).isEmpty();
    }

    /** Fills blanks with defaults and trims; never null fields. */
    public static TagSpec normalize(TagSpec s) {
        if (s == null) return new TagSpec("", "", DEFAULT_BRACKET, DEFAULT_COLOR, "", "");
        return new TagSpec(nz(s.text()), nz(s.emoji()), nz(s.bracket()).isEmpty() ? DEFAULT_BRACKET : nz(s.bracket()),
                nz(s.color()).isEmpty() ? DEFAULT_COLOR : nz(s.color()), nz(s.effect()), nz(s.nameColor()));
    }

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    /** The custom colour item (solid / gradient2 / gradient3) a spec colour string needs, or empty when it is a catalogue id. */
    public static Optional<String> customKind(String color) {
        if (color == null || !color.startsWith("#")) return Optional.empty();
        int stops = color.split(",", -1).length;
        return Optional.of(stops == 1 ? "solid" : stops == 2 ? "gradient2" : "gradient3");
    }

    /**
     * Resolves every component of a (normalised) spec to its catalogue item. Err(INVALID_TAG) on unknown ids or malformed/low-contrast
     * custom colours. The returned list holds one item per non-empty component (colour, bracket, emoji, effect).
     */
    public static Result<List<TagCatalog.Item>> items(TagSpec spec, TagCatalog cat) {
        List<TagCatalog.Item> out = new ArrayList<>(4);
        String color = spec.color();
        if (color.startsWith("#")) {
            if (!TagColors.CUSTOM.matcher(color).matches()) {
                return Result.err(ErrorCode.INVALID_TAG, "color_custom");
            }
            for (int stop : TagColors.parseStops(color)) {
                String why = ContrastCheck.reasonKey(stop, cat.look());
                if (!why.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, why);
            }
            Optional<TagCatalog.Item> c = cat.find(KIND_CUSTOM, customKind(color).orElse("solid"));
            if (c.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, "color_custom_off");
            out.add(c.get());
        } else {
            Optional<TagCatalog.Item> c = cat.find(KIND_COLOR, color);
            if (c.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, "color_unknown:" + color);
            out.add(c.get());
        }
        Optional<TagCatalog.Item> b = cat.find(KIND_BRACKET, spec.bracket());
        if (b.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, "bracket_unknown:" + spec.bracket());
        out.add(b.get());
        if (!spec.emoji().isEmpty()) {
            Optional<TagCatalog.Item> e = cat.find(KIND_EMOJI, spec.emoji());
            if (e.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, "emoji_unknown:" + spec.emoji());
            out.add(e.get());
        }
        if (!spec.effect().isEmpty()) {
            Optional<TagCatalog.Item> f = cat.find(KIND_EFFECT, spec.effect());
            if (f.isEmpty()) return Result.err(ErrorCode.INVALID_TAG, "effect_unknown:" + spec.effect());
            out.add(f.get());
        }
        if (!spec.nameColor().isEmpty() && !TagColors.NAME_COLORS.containsKey(spec.nameColor())) {
            return Result.err(ErrorCode.INVALID_TAG, "name_color:" + spec.nameColor());
        }
        return Result.ok(out);
    }

    /** Highest minTier among the spec's components (what the leader's rank must reach to keep this selection). */
    public static int requiredTier(TagSpec spec, TagCatalog cat) {
        Result<List<TagCatalog.Item>> r = items(normalize(spec), cat);
        if (!(r instanceof Result.Ok<List<TagCatalog.Item>> ok)) return 0;
        int max = 0;
        for (TagCatalog.Item it : ok.value()) max = Math.max(max, it.minTier());
        return max;
    }

    /** First lock reason among the spec's components, or empty when everything is unlocked. */
    public static Optional<String> firstLock(List<TagCatalog.Item> items, int clanLevel, int leaderRankTier) {
        for (TagCatalog.Item it : items) {
            Optional<String> r = lockReason(it, clanLevel, leaderRankTier);
            if (r.isPresent()) return r;
        }
        return Optional.empty();
    }
}
