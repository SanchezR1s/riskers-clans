package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.Result;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * THE single text pipeline (design 5.2) for EVERY user string: tag, clan name, motto, join-request message, reasons, notices.
 * Pure and static, no IO, unit-tested with the vector corpus (leetspeak, ASCII/Cyrillic/Greek confusables, PUA, MiniMessage, section sign, zalgo, bidi, zero-width).
 */
public final class TagSanitizer {
    private TagSanitizer() {}

    public record Sanitized(String value, String skeleton) {}

    public static final int TAG_MIN = 2, TAG_MAX = 5, NAME_MIN = 3, NAME_MAX = 16;
    private static final int N_TILDE = 0x00D1;

    // ---------------------------------------------------------------- confusables (applied to the UPPERCASED, diacritic-stripped text)
    private static final Map<Integer, String> CONFUSABLES = new HashMap<>();

    private static void conf(String from, String to) {
        for (int i = 0; i < from.length(); i++) CONFUSABLES.put((int) from.charAt(i), String.valueOf(to.charAt(i)));
    }

    static {
        // leetspeak digits and the I/L/1 family (design 5.2.4)
        conf("0134578", "OIEASTB");
        conf("L", "I");
        // Cyrillic capitals that look Latin
        conf("АВЕКМНОРСТУХІЈЅЬЗЧ",
                "ABEKMHOPCTYXIJSBEY");
        // Greek capitals that look Latin
        conf("ΑΒΕΖΗΙΚΜΝΟΡΤΥΧϹ", "ABEZHIKMNOPTYXC");
        // Latin letters with no diacritic decomposition
        conf("ØĐŁÞ", "ODIP");
        // symbols used as letters
        conf("|!$@", "IISA");
    }

    /** Skeleton for UNIQUE(tag_key)/UNIQUE(name_key) and bad-word substring checks: fold confusables, N-tilde to N, collapse repeats. */
    public static String skeleton(String s) { return skeleton(s, null); }

    /** Same with extra confusables that win over the built-in ones (C5, matching only: never use it for UNIQUE keys). */
    public static String skeleton(String s, Map<Integer, String> extra) {
        if (s == null || s.isEmpty()) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC);
        n = Normalizer.normalize(n, Normalizer.Form.NFD);
        n = n.toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); ) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK || type == Character.COMBINING_SPACING_MARK) continue;
            String mapped = extra == null ? null : extra.get(cp);
            if (mapped == null) mapped = CONFUSABLES.get(cp);
            if (mapped != null) { sb.append(mapped); continue; }
            if (Character.isLetterOrDigit(cp)) sb.appendCodePoint(cp);
            // everything else (space, punctuation, format characters) is dropped from the skeleton
        }
        String t = sb.toString().replace("RN", "M").replace("VV", "W");
        StringBuilder out = new StringBuilder(t.length());
        int prev = -1;
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (cp != prev) out.appendCodePoint(cp);
            prev = cp;
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- tag
    /** 2-5 chars [A-Z0-9] plus N-tilde, NFKC + uppercase; anything else is REJECTED (Err INVALID_TAG), never silently trimmed. */
    public static Result<Sanitized> tag(String raw, Set<String> reserved, List<String> badwords) {
        return tag(raw, reserved, badwords, List.of());
    }

    public static Result<Sanitized> tag(String raw, Set<String> reserved, List<String> badwords, List<String> allow) {
        return tag(raw, reserved, badwords, allow, TextRules.DEFAULT);
    }

    public static Result<Sanitized> tag(String raw, Set<String> reserved, List<String> badwords, List<String> allow, TextRules rules) {
        if (raw == null) return Result.err(ErrorCode.INVALID_TAG, "empty");
        String n = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().toUpperCase(Locale.ROOT);
        n = Normalizer.normalize(n, Normalizer.Form.NFKC); // uppercase may change composition
        int len = n.codePointCount(0, n.length());
        if (len < com.cobblegames.clans.config.LiveRules.get().tagMin() || len > com.cobblegames.clans.config.LiveRules.get().tagMax()) {
            return Result.err(ErrorCode.INVALID_TAG, "length:" + com.cobblegames.clans.config.LiveRules.get().tagMin() + "-" + com.cobblegames.clans.config.LiveRules.get().tagMax());
        }
        for (int i = 0; i < n.length(); ) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            boolean ok = (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9') || cp == N_TILDE || rules.tagCharAllowed(cp);
            if (!ok) return Result.err(ErrorCode.INVALID_TAG, "charset");
        }
        String sk = skeleton(n);
        if (isReserved(sk, reserved)) return Result.err(ErrorCode.INVALID_TAG, "reserved");
        if (containsBadword(matchSkeleton(n, sk, rules), badwords, allow, rules)) return Result.err(ErrorCode.BAD_WORD, "tag");
        return Result.ok(new Sanitized(n, sk));
    }

    // ---------------------------------------------------------------- clan name
    /** 3-16 chars from the explicit allow-list (A-Za-z0-9, space, N/n tilde, acute vowels, u-diaeresis). */
    public static Result<Sanitized> clanName(String raw, Set<String> reserved, List<String> badwords) {
        return clanName(raw, reserved, badwords, List.of());
    }

    public static Result<Sanitized> clanName(String raw, Set<String> reserved, List<String> badwords, List<String> allow) {
        return clanName(raw, reserved, badwords, allow, TextRules.DEFAULT);
    }

    public static Result<Sanitized> clanName(String raw, Set<String> reserved, List<String> badwords, List<String> allow, TextRules rules) {
        if (raw == null) return Result.err(ErrorCode.INVALID_NAME, "empty");
        String n = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        boolean lastSpace = true; // trims leading spaces
        for (int i = 0; i < n.length(); ) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.CONTROL) return Result.err(ErrorCode.INVALID_NAME, "control");
            if (cp == ' ' || type == Character.SPACE_SEPARATOR) {
                if (!lastSpace) sb.append(' ');
                lastSpace = true;
                continue;
            }
            if (!nameCharAllowed(cp) && !rules.nameCharAllowed(cp)) {
                return Result.err(ErrorCode.INVALID_NAME, "charset");
            }
            sb.appendCodePoint(cp);
            lastSpace = false;
        }
        String name = sb.toString();
        if (name.endsWith(" ")) name = name.substring(0, name.length() - 1);
        int len = name.codePointCount(0, name.length());
        if (len < com.cobblegames.clans.config.LiveRules.get().nameMin() || len > com.cobblegames.clans.config.LiveRules.get().nameMax()) {
            return Result.err(ErrorCode.INVALID_NAME, "length:" + com.cobblegames.clans.config.LiveRules.get().nameMin() + "-" + com.cobblegames.clans.config.LiveRules.get().nameMax());
        }
        if (name.codePoints().noneMatch(Character::isLetter)) {
            return Result.err(ErrorCode.INVALID_NAME, "no_letter");
        }
        String sk = skeleton(name);
        if (sk.length() < 2) return Result.err(ErrorCode.INVALID_NAME, "short");
        if (isReserved(sk, reserved)) return Result.err(ErrorCode.INVALID_NAME, "reserved");
        for (String token : name.split(" ")) {
            if (isReserved(skeleton(token), reserved)) return Result.err(ErrorCode.INVALID_NAME, "reserved");
        }
        if (containsBadword(matchSkeleton(name, sk, rules), badwords, allow, rules)) return Result.err(ErrorCode.BAD_WORD, "name");
        return Result.ok(new Sanitized(name, sk));
    }

    private static boolean nameCharAllowed(int cp) {
        if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z') || (cp >= '0' && cp <= '9')) return true;
        switch (cp) {
            case 0x00D1: case 0x00F1:                                        // N/n tilde
            case 0x00C1: case 0x00C9: case 0x00CD: case 0x00D3: case 0x00DA: // acute capitals
            case 0x00E1: case 0x00E9: case 0x00ED: case 0x00F3: case 0x00FA: // acute lowercase
            case 0x00DC: case 0x00FC:                                        // u diaeresis
                return true;
            default:
                return false;
        }
    }

    // ---------------------------------------------------------------- free text
    /** Motto and messages: NFC, trim, collapse spaces, reject controls/Cf/PUA/Mn (a lone composed tilde is fine), reject angle brackets, ampersand and section sign. Shown as literal Text only. */
    public static Result<String> freeText(String raw, int maxLen) {
        if (raw == null) return Result.ok("");
        String n = Normalizer.normalize(raw, Normalizer.Form.NFC);
        StringBuilder sb = new StringBuilder(n.length());
        boolean lastSpace = true;
        for (int i = 0; i < n.length(); ) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '<' || cp == '>' || cp == '&' || cp == 0x00A7) {
                return Result.err(ErrorCode.INVALID_NAME, "text_symbols");
            }
            int type = Character.getType(cp);
            switch (type) {
                case Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE, Character.UNASSIGNED,
                     Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.NON_SPACING_MARK,
                     Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK ->
                    { return Result.err(ErrorCode.INVALID_NAME, "text_chars"); }
                case Character.SPACE_SEPARATOR -> {
                    if (!lastSpace) sb.append(' ');
                    lastSpace = true;
                }
                default -> {
                    sb.appendCodePoint(cp);
                    lastSpace = false;
                }
            }
        }
        String out = sb.toString();
        if (out.endsWith(" ")) out = out.substring(0, out.length() - 1);
        if (out.codePointCount(0, out.length()) > maxLen) {
            return Result.err(ErrorCode.INVALID_NAME, "text_long:" + maxLen);
        }
        return Result.ok(out);
    }

    // ---------------------------------------------------------------- shared checks
    /** Reserved entries are folded with the same skeleton, so callers may pass raw words. */
    public static boolean isReserved(String skeleton, Set<String> reserved) {
        if (reserved == null || reserved.isEmpty() || skeleton.isEmpty()) return false;
        for (String r : reserved) if (skeleton.equals(skeleton(r))) return true;
        return false;
    }

    /** Bad word as a substring of the skeleton, after removing the innocent {@code allow} fragments. */
    public static boolean containsBadword(String skeleton, List<String> badwords, List<String> allow) {
        return containsBadword(skeleton, badwords, allow, TextRules.DEFAULT);
    }

    /** The skeleton used for bad-word matching: the UNIQUE-key skeleton unless the rules add confusables. */
    public static String matchSkeleton(String text, String keySkeleton, TextRules rules) {
        return rules.confusables().isEmpty() ? keySkeleton : skeleton(text, rules.confusables());
    }

    public static boolean containsBadword(String skeleton, List<String> badwords, List<String> allow, TextRules rules) {
        Map<Integer, String> ex = rules.confusables().isEmpty() ? null : rules.confusables();
        if (badwords == null || badwords.isEmpty() || skeleton.isEmpty()) return false;
        String s = skeleton;
        if (allow != null) {
            for (String a : allow) {
                String as = skeleton(a, ex);
                if (!as.isEmpty()) s = s.replace(as, "#");
            }
        }
        for (String b : badwords) {
            String bs = skeleton(b, ex);
            if (bs.length() >= rules.minExact() && s.contains(bs)) return true; // folded entries shorter than 3 (e.g. "kkk" collapses to "K") would match everything
        }
        return false;
    }

    /**
     * Approximate match used for the PENDIENTE state (design 5.2.8): edit distance 1 between a bad word of at least 4 letters and any
     * window of the skeleton. Exact substrings are handled by {@link #containsBadword} (rejected outright).
     */
    public static boolean nearBadword(String skeleton, List<String> badwords) { return nearBadword(skeleton, badwords, TextRules.DEFAULT); }

    public static boolean nearBadword(String skeleton, List<String> badwords, TextRules rules) {
        if (badwords == null || skeleton.length() < 3 || rules.maxEdit() <= 0) return false;
        Map<Integer, String> ex = rules.confusables().isEmpty() ? null : rules.confusables();
        int d = rules.maxEdit();
        for (String b : badwords) {
            String bs = skeleton(b, ex);
            if (bs.length() < rules.minNear()) continue;
            for (int w = bs.length() - d; w <= bs.length() + d; w++) {
                if (w < 3 || w > skeleton.length()) continue;
                for (int i = 0; i + w <= skeleton.length(); i++) {
                    String win = skeleton.substring(i, i + w);
                    if (d == 1 ? editDistanceAtMostOne(bs, win) : levenshtein(bs, win) <= d) return true;
                }
            }
        }
        return false;
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    static boolean editDistanceAtMostOne(String a, String b) {
        int la = a.length(), lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        int i = 0, j = 0, edits = 0;
        while (i < la && j < lb) {
            if (a.charAt(i) == b.charAt(j)) { i++; j++; continue; }
            if (++edits > 1) return false;
            if (la == lb) { i++; j++; }
            else if (la > lb) i++;
            else j++;
        }
        edits += (la - i) + (lb - j);
        return edits <= 1;
    }
}
