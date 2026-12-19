package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Builds the 4 stored strings (chat MiniMessage, tab legacy-hex, nametag = tab, plain) from a spec, the EFFECTIVE tier and the clan state
 * (FROZEN = all grey 888888, no emoji/effect). Pure and static. Never throws: a malformed spec renders as the default grey tag.
 * <ul>
 *   <li>chat: {@code <gradient:#a:#b>[RKS]</gradient>} (Carbon is 100 % MiniMessage); emoji glyph tinted white.</li>
 *   <li>tab / nametag: TAB legacy {@code &#RRGGBB} before each colour run, at most {@link #MAX_LEGACY_LENGTH} characters (runs are merged/quantised).
 *       Same string for both surfaces: the nametag is a vanilla team prefix injected through TAB (design 5.5).</li>
 *   <li>plain: {@code [RKS]} for logs, Discord and the staff review view.</li>
 * </ul>
 * Animated effects are rendered statically here; animation lives in TAB animations.yml (v3) and never in per-clan state.
 */
public final class TagRenderer {
    private TagRenderer() {}

    public static final int FROZEN_RGB = ContrastCheck.FROZEN_GREY;
    public static final int MAX_LEGACY_LENGTH = 48;

    public static TagRender render(TagSpec spec, int effectiveTier, ClanState state, TagCatalog catalog) {
        try {
            if (state == ClanState.DISBANDED) return TagRender.EMPTY;
            TagSpec s = TagPolicy.normalize(spec);
            if (s.text().isEmpty()) return TagRender.EMPTY;
            boolean frozen = state == ClanState.FROZEN;
            TagLook look = catalog.look();
            if (frozen) s = new TagSpec(s.text(), "", s.bracket(), TagColors.hex(look.frozenRgb()), "", "");
            else s = degrade(s, effectiveTier, catalog);
            return build(s, frozen, catalog);
        } catch (RuntimeException e) {
            return fallback(spec == null ? "" : spec.text(), catalog.look());
        }
    }

    /** Grey [TEXT] used for DEFAULT/PENDING/REJECTED tags and as the never-throw fallback. */
    public static TagRender grey(String text, String bracket, TagCatalog catalog) {
        TagSpec s = new TagSpec(text, "", bracket == null || bracket.isEmpty() ? TagPolicy.DEFAULT_BRACKET : bracket,
                TagColors.hex(catalog.look().frozenRgb()), "", "");
        try {
            return build(s, true, catalog);
        } catch (RuntimeException e) {
            return fallback(text, catalog.look());
        }
    }

    /**
     * Grey version of an already stored render, used when the clan's state is FROZEN at snapshot time (the stored
     * tag_render is written at tag-change time and does not follow tax/admin state changes). Built from {@code plain}.
     */
    public static TagRender frozen(TagRender stored) { return frozen(stored, TagLook.live()); }

    public static TagRender frozen(TagRender stored, TagLook look) {
        if (stored == null || stored.plain() == null || stored.plain().isEmpty()) return TagRender.EMPTY;
        String p = stored.plain().replace("<", "\\<");
        String g = look.frozenHex();
        String legacy = "&#" + g.substring(1).toUpperCase(java.util.Locale.ROOT) + stored.plain();
        return new TagRender("<" + g + ">" + p + "</" + g + ">", legacy, legacy, stored.plain());
    }

    private static TagRender fallback(String text, TagLook look) {
        String t = text == null ? "" : text.replaceAll("[^A-Z0-9Ñ]", "");
        if (t.isEmpty()) return TagRender.EMPTY;
        String g = look.frozenHex();
        String body = look.fallbackLeft() + t + look.fallbackRight();
        String legacy = "&#" + g.substring(1).toUpperCase(java.util.Locale.ROOT) + body;
        return new TagRender("<" + g + ">" + body + "</" + g + ">", legacy, legacy, body);
    }

    // ---------------------------------------------------------------- degradation
    /** Best permitted substitute when the leader's rank lapsed: animated to static gradient to solid colour. */
    public static TagSpec degrade(TagSpec spec, int allowedTier, TagCatalog catalog) {
        TagSpec s = TagPolicy.normalize(spec);

        // effect: animated falls back to the best static effect allowed, otherwise none
        String effect = s.effect();
        if (!effect.isEmpty()) {
            Optional<TagCatalog.Item> it = catalog.find(TagPolicy.KIND_EFFECT, effect);
            if (it.isEmpty() || it.get().minTier() > allowedTier) {
                boolean animated = it.isPresent() && it.get().display().startsWith("animated:");
                effect = "";
                if (animated) {
                    int best = -1;
                    for (TagCatalog.Item c : catalog.all(TagPolicy.KIND_EFFECT)) {
                        if (c.display().startsWith("static:") && c.minTier() <= allowedTier && c.minTier() > best) { best = c.minTier(); effect = c.id(); }
                    }
                }
            }
        }

        String emoji = s.emoji();
        if (!emoji.isEmpty()) {
            Optional<TagCatalog.Item> it = catalog.find(TagPolicy.KIND_EMOJI, emoji);
            if (it.isEmpty() || it.get().minTier() > allowedTier) emoji = "";
        }

        String bracket = s.bracket();
        Optional<TagCatalog.Item> bi = catalog.find(TagPolicy.KIND_BRACKET, bracket);
        if (bi.isEmpty() || bi.get().minTier() > allowedTier) bracket = TagPolicy.DEFAULT_BRACKET;

        String color = degradeColor(s.color(), allowedTier, catalog);
        return new TagSpec(s.text(), emoji, bracket, color, effect, s.nameColor());
    }

    private static String degradeColor(String color, int allowedTier, TagCatalog catalog) {
        int[] stops;
        if (color.startsWith("#")) {
            if (!TagColors.CUSTOM.matcher(color).matches()) return TagPolicy.DEFAULT_COLOR;
            stops = TagColors.parseStops(color);
            if (tierOf(catalog, TagPolicy.customKind(color).orElse("solid")) <= allowedTier) return color;
            if (stops.length == 3 && tierOf(catalog, "gradient2") <= allowedTier) {
                return TagColors.join(new int[]{stops[0], stops[2]});
            }
        } else {
            Optional<TagCatalog.Item> it = catalog.find(TagPolicy.KIND_COLOR, color);
            if (it.isPresent() && it.get().minTier() <= allowedTier) return color;
            if (it.isEmpty()) return TagPolicy.DEFAULT_COLOR;
            stops = TagColors.parseStops(it.get().display());
        }
        // nearest allowed catalogue SOLID colour to the first stop
        List<TagCatalog.Item> solids = new ArrayList<>();
        List<Integer> rgbs = new ArrayList<>();
        for (TagCatalog.Item c : catalog.all(TagPolicy.KIND_COLOR)) {
            if (c.minTier() <= allowedTier && c.display().indexOf(',') < 0) {
                solids.add(c);
                rgbs.add(TagColors.parseHex(c.display()));
            }
        }
        int idx = TagColors.nearestIndex(stops[0], rgbs);
        return idx < 0 ? TagPolicy.DEFAULT_COLOR : solids.get(idx).id();
    }

    private static int tierOf(TagCatalog catalog, String customId) {
        return catalog.find(TagPolicy.KIND_CUSTOM, customId).map(TagCatalog.Item::minTier).orElse(Integer.MAX_VALUE);
    }

    // ---------------------------------------------------------------- building
    private record Seg(String s, int rgb, boolean glyph) {}

    private static TagRender build(TagSpec s, boolean frozen, TagCatalog catalog) {
        String left = "", right = "";
        Optional<TagCatalog.Item> bi = catalog.find(TagPolicy.KIND_BRACKET, s.bracket());
        if (bi.isPresent()) {
            String d = bi.get().display();
            int bar = d.indexOf('|');
            left = d.substring(0, bar);
            right = d.substring(bar + 1);
        } else if (s.bracket().equals(TagPolicy.DEFAULT_BRACKET)) {
            left = catalog.look().fallbackLeft();
            right = catalog.look().fallbackRight();
        }
        String glyph = "";
        if (!frozen && !s.emoji().isEmpty()) glyph = catalog.find(TagPolicy.KIND_EMOJI, s.emoji()).map(TagCatalog.Item::display).orElse("");

        int[] stops = paintStops(s, frozen, catalog);
        String body = left + s.text() + right;
        int[] cps = body.codePoints().toArray();

        // per character colours for the gradient part
        List<Seg> segs = new ArrayList<>();
        TagLook look = catalog.look();
        if (!glyph.isEmpty()) segs.add(new Seg(glyph, look.emojiTint(), true));
        for (int i = 0; i < cps.length; i++) {
            double t = cps.length == 1 ? 0.0 : (double) i / (cps.length - 1);
            segs.add(new Seg(new String(Character.toChars(cps[i])), TagColors.sample(stops, t), false));
        }

        String nameCode = "";
        if (!frozen && !s.nameColor().isEmpty() && TagColors.NAME_COLORS.containsKey(s.nameColor())) {
            nameCode = "&" + (char) TagColors.NAME_COLORS.get(s.nameColor())[0];
        }
        String tab = legacy(segs, nameCode, look.legacyMax());
        String chat = chat(glyph, body, stops, look.emojiTint());
        String plain = body;
        return new TagRender(chat, tab, tab, plain);
    }

    /** Colour stops after applying the effect (static looks; animated ones use their palette statically). */
    static int[] paintStops(TagSpec s, boolean frozen, TagCatalog catalog) {
        if (frozen) return new int[]{catalog.look().frozenRgb()};
        int[] base;
        if (s.color().startsWith("#")) {
            base = TagColors.CUSTOM.matcher(s.color()).matches() ? TagColors.parseStops(s.color()) : new int[]{0xFFFFFF};
        } else {
            base = catalog.find(TagPolicy.KIND_COLOR, s.color()).map(i -> TagColors.parseStops(i.display())).orElse(new int[]{0xFFFFFF});
        }
        String effect = s.effect();
        if (effect.isEmpty() || catalog.find(TagPolicy.KIND_EFFECT, effect).isEmpty()) return base;
        TagLook.Effect fx = catalog.look().effect(effect);
        if (fx == null) return base; // pulse and unknown effects: base colours (animation is TAB-side, v3)
        if (fx.mode().equals(TagLook.MODE_LIGHTEN_MID)) {
            int mid = TagColors.sample(base, 0.5);
            return new int[]{base[0], TagColors.lighten(mid, fx.lighten()), base[base.length - 1]};
        }
        return fx.stops().clone();
    }

    // ---------------------------------------------------------------- chat (MiniMessage)
    private static String chat(String glyph, String body, int[] stops, int emojiTint) {
        StringBuilder sb = new StringBuilder();
        String tint = TagColors.hex(emojiTint);
        if (!glyph.isEmpty()) sb.append('<').append(tint).append('>').append(glyph).append("</").append(tint).append('>');
        String esc = mmEscape(body);
        if (stops.length == 1) {
            String h = TagColors.hex(stops[0]);
            sb.append('<').append(h).append('>').append(esc).append("</").append(h).append('>');
        } else {
            sb.append("<gradient");
            for (int st : stops) sb.append(':').append(TagColors.hex(st));
            sb.append('>').append(esc).append("</gradient>");
        }
        return sb.toString();
    }

    static String mmEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<' || c == '\\') sb.append('\\');
            sb.append(c);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- tab / nametag (TAB legacy)
    private static String legacy(List<Seg> segs, String trailing, int max) {
        String natural = emit(segs, -1) + trailing;
        if (natural.length() <= max) return natural;
        int gradientChars = 0;
        for (Seg g : segs) if (!g.glyph()) gradientChars++;
        for (int runs = gradientChars - 1; runs >= 1; runs--) {
            String attempt = emit(segs, runs) + trailing;
            if (attempt.length() <= max) return attempt;
        }
        return emit(segs, 1) + trailing;
    }

    /** runs < 0 keeps every character colour (merging equal neighbours); runs >= 1 partitions the gradient characters into that many groups. */
    private static String emit(List<Seg> segs, int runs) {
        List<Seg> work = segs;
        if (runs >= 1) {
            int n = 0;
            for (Seg g : segs) if (!g.glyph()) n++;
            work = new ArrayList<>(segs.size());
            int idx = 0;
            for (Seg g : segs) {
                if (g.glyph()) { work.add(g); continue; }
                int group = Math.min(runs - 1, (int) ((long) idx * runs / n));
                int groupStart = (int) Math.ceil((double) group * n / runs);
                int groupEnd = (int) Math.ceil((double) (group + 1) * n / runs) - 1;
                int centerIdx = Math.max(groupStart, Math.min(groupEnd, (groupStart + groupEnd) / 2));
                Seg center = nthGradient(segs, centerIdx);
                work.add(new Seg(g.s(), center.rgb(), false));
                idx++;
            }
        }
        StringBuilder sb = new StringBuilder();
        int last = -1;
        for (Seg g : work) {
            if (g.rgb() != last) {
                sb.append("&#").append(TagColors.hex6(g.rgb()));
                last = g.rgb();
            }
            sb.append(g.s());
        }
        return sb.toString();
    }

    private static Seg nthGradient(List<Seg> segs, int n) {
        int i = 0;
        for (Seg g : segs) {
            if (g.glyph()) continue;
            if (i == n) return g;
            i++;
        }
        return segs.get(segs.size() - 1);
    }
}
