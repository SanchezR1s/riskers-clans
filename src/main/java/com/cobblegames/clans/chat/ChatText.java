package com.cobblegames.clans.chat;

import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pure text helpers of the clan chat (no server, no I/O): player text sanitising and the template renderer.
 * Templates use {@code &} colour codes ({@code &c}, {@code &#RRGGBB}, {@code &l}...) because the message catalogue forbids the section sign.
 */
public final class ChatText {
    private ChatText() {}

    /** {@code &c}, {@code &l}, {@code &r}... and {@code &#RRGGBB}. */
    private static final Pattern CODES = Pattern.compile("&(#[0-9a-fA-F]{6}|[0-9a-fk-orA-FK-OR])");

    public enum Problem { EMPTY, TOO_LONG }

    /** Result of {@link #sanitize}: either a clean text or the reason it was refused. */
    public record Clean(String text, Problem problem) {
        public boolean ok() { return problem == null; }
    }

    /**
     * Cleans one player message. Removes the section sign, control characters, private-use characters (the rank/gym badge glyphs live there: a
     * player must not be able to forge a badge), collapses whitespace and, unless {@code allowFormat}, strips every {@code &} colour code.
     * The length limit counts the characters left AFTER stripping, in code points.
     */
    public static Clean sanitize(String raw, boolean allowFormat, int max) {
        if (raw == null) return new Clean("", Problem.EMPTY);
        if (raw.length() > Math.max(64, max * 4L)) return new Clean("", Problem.TOO_LONG);   // before any regex work
        StringBuilder sb = new StringBuilder(raw.length());
        boolean lastSpace = true;
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0xA7 || cp == 0x7f || cp == 0x200b || cp == 0xfeff || cp == 0x2028 || cp == 0x2029) continue;
            if (isPrivateUse(cp) || Character.getType(cp) == Character.SURROGATE || Character.getType(cp) == Character.UNASSIGNED) continue;
            boolean spaceLike = cp == ' ' || cp == 9 || cp == 10 || cp == 13 || Character.isSpaceChar(cp);
            if (spaceLike) {
                if (!lastSpace) sb.append(' ');
                lastSpace = true;
                continue;
            }
            if (Character.isISOControl(cp)) continue;
            sb.appendCodePoint(cp);
            lastSpace = false;
        }
        String s = sb.toString().trim();
        if (!allowFormat) {
            String prev;
            do {                                  // "&&cc" becomes "&c" after one pass: repeat until stable
                prev = s;
                s = CODES.matcher(s).replaceAll("");
            } while (!s.equals(prev));
            s = s.trim();
        }
        if (s.isEmpty()) return new Clean("", Problem.EMPTY);
        if (visibleLength(s, allowFormat) > max) return new Clean(s, Problem.TOO_LONG);
        return new Clean(s, null);
    }

    private static boolean isPrivateUse(int cp) {
        return (cp >= 0xE000 && cp <= 0xF8FF) || (cp >= 0xF0000 && cp <= 0xFFFFD) || (cp >= 0x100000 && cp <= 0x10FFFD);
    }

    /** Code points a reader sees (colour codes of an allowed message do not count). */
    static int visibleLength(String s, boolean codesAllowed) {
        String v = codesAllowed ? CODES.matcher(s).replaceAll("") : s;
        return v.codePointCount(0, v.length());
    }

    /** Removes the codes from a text that arrived over the wire (a remote node may be a different version). */
    public static String stripCodes(String s) {
        String prev;
        do {
            prev = s;
            s = CODES.matcher(s).replaceAll("");
        } while (!s.equals(prev));
        return s;
    }

    /** Plain version for logs: no codes, no control characters. */
    public static String forLog(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    // ------------------------------------------------------------------------------------------------ rendering

    /**
     * Renders {@code template}. {@code {tag}} takes a ready-made Text from {@code texts}; every other {@code {name}} takes a string from
     * {@code strings} (inserted literally, never parsed, except the one named {@code codesIn}, whose {@code &} codes are honoured when
     * {@code codesAllowed}). The style in force where a placeholder sits carries into it. An empty Text placeholder followed by a space eats the space.
     */
    public static MutableText render(String template, Map<String, Text> texts, Map<String, String> strings, String codesIn, boolean codesAllowed) {
        MutableText out = Text.empty();
        Style style = Style.EMPTY.withColor(0xFFFFFF);
        int i = 0;
        while (i < template.length()) {
            int open = template.indexOf('{', i);
            int close = open < 0 ? -1 : template.indexOf('}', open);
            if (open < 0 || close < 0) {
                appendCodes(out, template.substring(i), style, true);
                break;
            }
            if (open > i) style = appendCodes(out, template.substring(i, open), style, true);
            String name = template.substring(open + 1, close);
            i = close + 1;
            Text t = texts.get(name);
            if (t != null) {
                if (t.getString().isEmpty()) {
                    if (i < template.length() && template.charAt(i) == ' ') i++;
                } else {
                    out.append(t);
                }
                continue;
            }
            String v = strings.get(name);
            if (v == null) {
                style = appendCodes(out, "{" + name + "}", style, true);
                continue;
            }
            appendCodes(out, v, style, name.equals(codesIn) && codesAllowed);
        }
        return out;
    }

    /** Appends {@code s} with {@code style}; when {@code parse}, {@code &} codes change the style as they go. Returns the style at the end. */
    static Style appendCodes(MutableText out, String s, Style style, boolean parse) {
        if (!parse) {
            if (!s.isEmpty()) out.append(Text.literal(s).setStyle(style));
            return style;
        }
        StringBuilder run = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '&' && i + 1 < s.length()) {
                if (s.charAt(i + 1) == '#' && isHex(s, i + 2, 6)) {
                    flush(out, run, style);
                    style = Style.EMPTY.withColor(Integer.parseInt(s.substring(i + 2, i + 8), 16));
                    i += 8;
                    continue;
                }
                Formatting f = Formatting.byCode(Character.toLowerCase(s.charAt(i + 1)));
                if (f != null) {
                    flush(out, run, style);
                    style = f == Formatting.RESET ? Style.EMPTY.withColor(0xFFFFFF) : f.isColor() ? Style.EMPTY.withColor(f) : style.withFormatting(f);
                    i += 2;
                    continue;
                }
            }
            run.append(ch);
            i++;
        }
        flush(out, run, style);
        return style;
    }

    private static boolean isHex(String s, int from, int n) {
        if (from + n > s.length()) return false;
        for (int k = from; k < from + n; k++) if (Character.digit(s.charAt(k), 16) < 0) return false;
        return true;
    }

    private static void flush(MutableText out, StringBuilder run, Style style) {
        if (run.length() == 0) return;
        out.append(Text.literal(run.toString()).setStyle(style));
        run.setLength(0);
    }
}
