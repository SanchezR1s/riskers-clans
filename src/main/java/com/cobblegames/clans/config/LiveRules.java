package com.cobblegames.clans.config;

import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live rule values of C3 (tag, tax, ranking, week calendar, streak, claims, UI, composer) and C11 (tier grace, rank ladder), rebuilt from
 * clan_settings by {@link #apply} on every settings change ({@code SettingsHolder.publish}). One immutable {@link Params} behind a volatile
 * reference: readers do a volatile read, no IO, no lookup. Defaults equal the literals that used to live in code, and a missing or invalid
 * row keeps its default (writes are validated before they reach the DB, see {@link #validateExtra}). Pure.
 */
public final class LiveRules {
    private LiveRules() {}

    private static final long DAY = 86_400L;
    private static final long WEEK = 7L * DAY;

    /** One happy-hour window: weekday, start and end as minute of the day (end may be 1440 = midnight). */
    public record Window(DayOfWeek day, int startMin, int endMin) {}

    /** Parsed happy-hour schedule. Compared by identity on the hot path (a new instance per settings change that touches it). */
    public static final class HappyWindows {
        private final List<Window> windows;
        private final String source;
        HappyWindows(List<Window> w, String source) { this.windows = List.copyOf(w); this.source = source; }
        public List<Window> windows() { return windows; }
        public String source() { return source; }
    }

    public record Params(
            long tagChangeCooldownS, long tierGraceS, int tagMin, int tagMax, int nameMin, int nameMax,
            int taxMinBilled, int taxDisbandAt, long taxPauseCooldownS,
            long rankMemberCap, double rankNormalizeN, int rankMinClans, int rankWinsForPromotion,
            int[] divisionMinLevels, int[] levelTags, int extraMissionFromLevel,
            int weekCloseDelayMin, HappyWindows happy,
            int streakMinDonePct, long crownDays,
            int passXpBonusGold, int passXpBonusSilver, int passXpBonusBronze, long passXpBonusMinClanS,
            int claimsMaxPerOwner,
            int rankingPageSize, int directoryPageSize, long adminContributeMax,
            boolean itemRequireOnlineMode,
            String composerSeparator, String[] composerDropOrder) {}

    public static final String DEF_HAPPY = "SAT 18:00-20:00,SUN 12:00-14:00";
    public static final String DEF_DIVISIONS = "1,3,5";
    public static final String DEF_LEVEL_TAGS = "0,1,2,3,5";
    public static final String DEF_DROP_ORDER = "emoji,badge";

    public static final Params DEFAULT = new Params(
            7 * DAY, 7 * DAY, 2, 5, 3, 16,
            3, 4, 12 * WEEK,
            600L, 10.0, 4, 2,
            new int[] {1, 3, 5}, new int[] {0, 1, 2, 3, 5}, 4,
            10, parseHappy(DEF_HAPPY),
            75, 7,
            10, 7, 5, 24 * 3600L,
            64,
            10, 8, 10_000L,
            false,
            " ", new String[] {"emoji", "badge"});

    private static volatile Params live = DEFAULT;

    /** Volatile read, no IO: safe on any thread. */
    public static Params get() { return live; }

    /** Test hook and boot reset. */
    public static void reset() { live = DEFAULT; }

    public static void apply(ClanSettings s) {
        Params d = DEFAULT;
        Map<String, String> r = s.raw();
        int tagMin = (int) num(r, "tagMinLen", d.tagMin(), 1, 12), tagMax = (int) num(r, "tagMaxLen", d.tagMax(), 1, 12);
        if (tagMin > tagMax) { tagMin = d.tagMin(); tagMax = d.tagMax(); }
        int nameMin = (int) num(r, "nameMinLen", d.nameMin(), 1, 32), nameMax = (int) num(r, "nameMaxLen", d.nameMax(), 1, 32);
        if (nameMin > nameMax) { nameMin = d.nameMin(); nameMax = d.nameMax(); }
        int[] div = ints(r.get("divisionMinLevels"));
        if (!validDivisions(div)) div = d.divisionMinLevels();
        int[] tags = ints(r.get("levelTags"));
        if (!validLevelTags(tags)) tags = d.levelTags();
        HappyWindows prev = live.happy();
        String hs = r.get("happyHourWindows");
        hs = hs == null || hs.isBlank() ? DEF_HAPPY : hs.trim();
        HappyWindows hw;
        if (hs.equals(prev.source())) hw = prev;                       // unchanged: keep the instance (identity compare on the hot path)
        else if (happyError(hs) == null) hw = parseHappy(hs);
        else hw = prev.source().equals(DEF_HAPPY) ? prev : parseHappy(DEF_HAPPY);
        String sep = r.get("composerSeparator");
        if (sep == null || separatorError(sep) != null) sep = d.composerSeparator();
        String[] order = dropOrder(r.get("composerDropOrder"));
        if (order == null) order = d.composerDropOrder();
        live = new Params(
                num(r, "tagChangeCooldownDays", 7, 0, 90) * DAY, num(r, "tierGraceDays", 7, 0, 90) * DAY, tagMin, tagMax, nameMin, nameMax,
                (int) num(r, "taxMinBilledMembers", d.taxMinBilled(), 0, 50), (int) num(r, "taxDisbandAtUnpaid", d.taxDisbandAt(), 2, 12),
                num(r, "taxPauseCooldownWeeks", 12, 1, 104) * WEEK,
                num(r, "rankMemberCap", d.rankMemberCap(), 1, 1_000_000), num(r, "rankNormalizeN", 10, 1, 1000),
                (int) num(r, "rankMinClansPerDivision", d.rankMinClans(), 1, 1000), (int) num(r, "rankWinsForPromotion", d.rankWinsForPromotion(), 1, 52),
                div, tags, (int) num(r, "extraMissionFromLevel", d.extraMissionFromLevel(), 1, 50),
                (int) num(r, "weekCloseDelayMinutes", d.weekCloseDelayMin(), 0, 360), hw,
                (int) num(r, "streakMinDonePct", d.streakMinDonePct(), 1, 100), num(r, "crownDays", d.crownDays(), 1, 60),
                (int) num(r, "passXpBonusGold", d.passXpBonusGold(), 0, 100),
                (int) num(r, "passXpBonusSilver", d.passXpBonusSilver(), 0, 100),
                (int) num(r, "passXpBonusBronze", d.passXpBonusBronze(), 0, 100),
                num(r, "passXpBonusMinClanHours", 24, 0, 720) * 3600L,
                (int) num(r, "claimsMaxPerOwner", d.claimsMaxPerOwner(), 1, 10_000),
                (int) num(r, "rankingPageSize", d.rankingPageSize(), 1, 50), (int) num(r, "directoryPageSize", d.directoryPageSize(), 1, 50),
                num(r, "adminContributeMax", d.adminContributeMax(), 1, 1_000_000_000L),
                Boolean.parseBoolean(r.getOrDefault("itemRequireOnlineMode", "false").trim()),
                sep, order);
    }

    // -------------------------------------------------------------------------------------------- derived helpers

    /** Division (0 BRONZE, 1 SILVER, 2 GOLD) the clan level gives. */
    public static int divisionIndex(int level) {
        int[] m = live.divisionMinLevels();
        int idx = 0;
        for (int i = 0; i < m.length; i++) if (level >= m[i]) idx = i;
        return idx;
    }

    /** Highest tag tier a clan level can reach (default L1 0, L2 1, L3 2, L4 3, L5+ 5). Levels past the list use the last value. */
    public static int levelTier(int level) {
        int[] t = live.levelTags();
        return t[Math.max(0, Math.min(level - 1, t.length - 1))];
    }

    // -------------------------------------------------------------------------------------------- parsing / validation

    private static long num(Map<String, String> r, String key, long def, long min, long max) {
        String v = r.get(key);
        if (v == null || v.isBlank()) return def;
        try {
            long n = Long.parseLong(v.trim());
            return n < min || n > max ? def : n;
        } catch (NumberFormatException e) { return def; }
    }

    private static int[] ints(String csv) {
        if (csv == null || csv.isBlank()) return null;
        String[] p = csv.trim().split(",", -1);
        int[] out = new int[p.length];
        try { for (int i = 0; i < p.length; i++) out[i] = Integer.parseInt(p[i].trim()); } catch (NumberFormatException e) { return null; }
        return out;
    }

    private static boolean validDivisions(int[] a) {
        if (a == null || a.length != 3) return false;
        for (int i = 0; i < 3; i++) if (a[i] < 1 || a[i] > 50 || (i > 0 && a[i] <= a[i - 1])) return false;
        return true;
    }

    private static boolean validLevelTags(int[] a) {
        if (a == null || a.length < 1 || a.length > 50) return false;
        for (int v : a) if (v < 0 || v > 5) return false;
        return true;
    }

    static String separatorError(String sep) {
        if (sep == null || sep.isEmpty() || sep.length() > 3) return "composerSeparator debe tener de 1 a 3 caracteres";
        if (sep.indexOf('<') >= 0 || sep.indexOf('>') >= 0 || sep.indexOf('\\') >= 0) return "composerSeparator no puede contener < > ni \\";
        boolean plain = true;
        for (int i = 0; i < sep.length(); i++) {
            char c = sep.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) plain = false;
        }
        if (plain) return "composerSeparator debe incluir algo que un apodo escrito por un jugador no pueda tener (un espacio o un simbolo)";
        return null;
    }

    static String[] dropOrder(String v) {
        if (v == null) return null;
        String[] p = v.trim().toLowerCase(Locale.ROOT).split("\\s*,\\s*", -1);
        if (p.length != 2) return null;
        boolean ok = (p[0].equals("emoji") && p[1].equals("badge")) || (p[0].equals("badge") && p[1].equals("emoji"));
        return ok ? p : null;
    }

    /** Spanish error of a happy-hour schedule, or null when valid. */
    public static String happyError(String v) {
        try { parseHappyStrict(v); return null; } catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    static HappyWindows parseHappy(String v) { return new HappyWindows(parseHappyStrict(v), v.trim()); }

    private static List<Window> parseHappyStrict(String v) {
        String bad = "happyHourWindows debe ser una lista como \"SAT 18:00-20:00,SUN 12:00-14:00\" (dia MON..SUN, horas HH:MM-HH:MM, hasta 6 ventanas)";
        if (v == null || v.isBlank()) throw new IllegalArgumentException(bad);
        String[] parts = v.trim().split("\\s*,\\s*", -1);
        if (parts.length > 6) throw new IllegalArgumentException(bad);
        List<Window> out = new ArrayList<>();
        for (String p : parts) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([A-Za-z]{3}) (\\d{1,2}):(\\d{2})-(\\d{1,2}):(\\d{2})$").matcher(p.trim());
            if (!m.matches()) throw new IllegalArgumentException(bad);
            DayOfWeek day = switch (m.group(1).toUpperCase(Locale.ROOT)) {
                case "MON" -> DayOfWeek.MONDAY; case "TUE" -> DayOfWeek.TUESDAY; case "WED" -> DayOfWeek.WEDNESDAY;
                case "THU" -> DayOfWeek.THURSDAY; case "FRI" -> DayOfWeek.FRIDAY; case "SAT" -> DayOfWeek.SATURDAY;
                case "SUN" -> DayOfWeek.SUNDAY; default -> throw new IllegalArgumentException(bad);
            };
            int sh = Integer.parseInt(m.group(2)), sm = Integer.parseInt(m.group(3)), eh = Integer.parseInt(m.group(4)), em = Integer.parseInt(m.group(5));
            if (sh > 23 || sm > 59 || eh > 24 || em > 59 || (eh == 24 && em != 0)) throw new IllegalArgumentException(bad);
            int s = sh * 60 + sm, e = eh * 60 + em;
            if (e <= s) throw new IllegalArgumentException("happyHourWindows: la hora final debe ser posterior a la inicial en \"" + p.trim() + "\"");
            for (Window w : out) {
                if (w.day() == day && s < w.endMin() && w.startMin() < e) throw new IllegalArgumentException("happyHourWindows: hay ventanas solapadas el mismo dia");
            }
            out.add(new Window(day, s, e));
        }
        return out;
    }

    /** Extra (per-key and cross-key) validation of a write; returns a Spanish error or null. */
    public static String validateExtra(String key, String value, ClanSettings cur) {
        String v = value == null ? "" : value.trim();
        switch (key) {
            case "happyHourWindows": return happyError(v);
            case "divisionMinLevels":
                return validDivisions(ints(v)) ? null : "divisionMinLevels necesita 3 niveles crecientes entre 1 y 50 (inicio de Bronce, Plata y Oro), p. ej. 1,3,5";
            case "levelTags":
                return validLevelTags(ints(v)) ? null : "levelTags necesita de 1 a 50 valores entre 0 y 5 (nivel de tag que desbloquea cada nivel de clan)";
            case "xpLiveFullNodes":
                if (v.isEmpty()) return "xpLiveFullNodes no puede estar vacio (deja al menos survival)";
                for (String n : v.split(",", -1)) if (!n.trim().matches("[A-Za-z0-9_-]{1,24}")) return "xpLiveFullNodes: \"" + n.trim() + "\" no es un id de nodo valido";
                return null;
            case "xpLiveMinVersion":
                return com.cobblegames.clans.xp.LiveXp.parseVersion(v) == null ? "xpLiveMinVersion debe ser una version numerica, p. ej. 0.1.6" : null;
            case "composerSeparator": return separatorError(value);
            case "composerDropOrder":
                return dropOrder(v) != null ? null : "composerDropOrder debe ser \"emoji,badge\" o \"badge,emoji\"";
            case "tagMinLen": if (cur != null && lng(v) > cv(cur, "tagMaxLen", 5)) return "tagMinLen no puede superar tagMaxLen (" + cv(cur, "tagMaxLen", 5) + ")"; return null;
            case "tagMaxLen": if (cur != null && lng(v) < cv(cur, "tagMinLen", 2)) return "tagMaxLen no puede ser menor que tagMinLen (" + cv(cur, "tagMinLen", 2) + ")"; return null;
            case "nameMinLen": if (cur != null && lng(v) > cv(cur, "nameMaxLen", 16)) return "nameMinLen no puede superar nameMaxLen (" + cv(cur, "nameMaxLen", 16) + ")"; return null;
            case "nameMaxLen": if (cur != null && lng(v) < cv(cur, "nameMinLen", 3)) return "nameMaxLen no puede ser menor que nameMinLen (" + cv(cur, "nameMinLen", 3) + ")"; return null;
            default: return null;
        }
    }

    private static long cv(ClanSettings cur, String key, long def) { String x = cur.raw().get(key); return x == null ? def : lng(x.trim()); }

    private static long lng(String v) { try { return Long.parseLong(v); } catch (NumberFormatException e) { return 0L; } }
}
