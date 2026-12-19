package com.cobblegames.clans.compose;

import com.cobblegames.clans.model.TagRender;

import java.util.regex.Pattern;

/**
 * Pure string building for the Carbon nickname (route C): {@code [clan tag] [gym leader badge] name}. The rank glyph stays in Carbon's
 * channel format ({@code <rank> <display_name>}), so the nickname starts with the clan tag. No Minecraft or Carbon classes here.
 * <p>
 * Carbon's own 3-16 character limit applies only to its {@code /nickname} command, not to the API setter (Gyms already sets longer
 * nicknames), so the cap here is {@code composerMaxLength} (visible characters, default 32). When the full form is too long the
 * parts are dropped in this order: tag emoji, gym badge. The name of the player is never shortened.
 */
public final class ClanNameComposer {
    private ClanNameComposer() {}

    public static final int DEFAULT_MAX_VISIBLE = 32;
    private static final Pattern TAGS = Pattern.compile("<[^<>]*>");
    private record EmojiPattern(int tint, Pattern pattern) {}
    private static volatile EmojiPattern leadingEmoji = new EmojiPattern(0xFFFFFF, build(0xFFFFFF));

    private static Pattern build(int tint) {
        String h = com.cobblegames.clans.tag.TagColors.hex(tint);
        return Pattern.compile("^<" + h + ">[\\uE000-\\uF8FF]</" + h + ">", Pattern.CASE_INSENSITIVE);
    }

    /** The emoji wrapper the renderer writes (C4 render.emojiTint; the whole private-use block, so a glyph range edit cannot break it). */
    private static Pattern leadingEmoji() {
        int tint = com.cobblegames.clans.tag.TagLook.live().emojiTint();
        EmojiPattern c = leadingEmoji;
        if (c.tint() == tint) return c.pattern();
        c = new EmojiPattern(tint, build(tint));
        leadingEmoji = c;
        return c.pattern();
    }

    /** @param leaderNicknameMm the gym leader nickname ("badge name", MiniMessage) or null/blank when the player leads no gym */
    public record Input(String playerName, TagRender tag, String leaderNicknameMm, int maxVisible) {}

    /** @param miniMessage null = this player should wear no composed nickname */
    public record Result(String miniMessage, String plain, boolean droppedEmoji, boolean droppedBadge) {
        public static final Result NONE = new Result(null, "", false, false);
    }

    public static Result compose(Input in) {
        String name = cleanName(in.playerName());
        if (name.isEmpty()) return Result.NONE;
        String chat = in.tag() == null || in.tag().chat() == null ? "" : in.tag().chat();
        boolean hasTag = !chat.isBlank();
        String leader = in.leaderNicknameMm() == null || in.leaderNicknameMm().isBlank() ? null : in.leaderNicknameMm();
        if (!hasTag && leader == null) return Result.NONE;
        int max = in.maxVisible() <= 0 ? DEFAULT_MAX_VISIBLE : in.maxVisible();
        if (!hasTag) return new Result(leader, plain(leader), false, false);   // gym leader without a clan: same as the old Gyms nickname

        String body = leader != null ? leader : name;
        var rules = com.cobblegames.clans.config.LiveRules.get();
        String sep = rules.composerSeparator();
        String curChat = chat;
        String curBody = body;
        boolean emojiDropped = false, badgeDropped = false;
        String full = curChat + sep + curBody;
        if (visible(full) <= max) return new Result(full, plain(full), false, false);
        for (String step : rules.composerDropOrder()) {
            if (step.equals("emoji")) {
                String noEmoji = leadingEmoji().matcher(curChat).replaceFirst("");
                emojiDropped = !noEmoji.equals(chat);
                curChat = noEmoji;
            } else {
                curBody = name;                    // the name of the player is always kept
                badgeDropped = leader != null;
            }
            String attempt = curChat + sep + curBody;
            if (visible(attempt) <= max) return new Result(attempt, plain(attempt), emojiDropped, badgeDropped);
        }
        String last = curChat + sep + name;   // always kept: tag + real name
        return new Result(last, plain(last), emojiDropped, badgeDropped);
    }

    /** Visible character count of a MiniMessage string (tags removed, escapes resolved, code points). */
    public static int visible(String mm) {
        String p = plain(mm);
        return p.codePointCount(0, p.length());
    }

    public static String plain(String mm) {
        if (mm == null) return "";
        return TAGS.matcher(mm).replaceAll("").replace("\\<", "<").replace("\\\\", "\\");
    }


    static String cleanName(String n) {
        if (n == null) return "";
        return n.replace("<", "").replace(">", "").replace("\\", "").trim();
    }
}
