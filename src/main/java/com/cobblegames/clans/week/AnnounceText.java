package com.cobblegames.clans.week;

import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionView;

import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Texts of the weekly announcements (plain strings; the announcer wraps them in Components, never with a section sign). The wording lives in
 * messages_es.json (keys week.*, hot-reloadable); numbers (goal, times) come from the live settings, so the text cannot drift from the rule.
 */
public final class AnnounceText {
    private AnnounceText() {}

    private static final Locale ES = Locale.forLanguageTag("es-CL");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm", ES);

    public static String money(long n) { return NumberFormat.getIntegerInstance(ES).format(n); }

    public static String divisionName(Division d) { return MembershipMessages.division(d); }

    /** "2 h 15 min" / "35 min". */
    public static String duration(long seconds) { return MembershipMessages.durationAnnounce(seconds); }

    /** Wednesday 20:00: top three per division from the live ranking order (ids sorted best first). */
    public static List<String> partial(List<Long> rankingIds, Map<Long, ClanView> clans) { return partial(rankingIds, clans, 3); }

    public static List<String> partial(List<Long> rankingIds, Map<Long, ClanView> clans, int topPerDivision) {
        Map<Division, List<String>> top = new EnumMap<>(Division.class);
        for (Long id : rankingIds) {
            ClanView c = clans.get(id);
            if (c == null || c.division() == null) continue;
            List<String> list = top.computeIfAbsent(c.division(), d -> new ArrayList<>());
            if (list.size() < topPerDivision) list.add(MembershipMessages.line("week.partial_entry", "pos", list.size() + 1, "clan", c.name()));
        }
        List<String> out = new ArrayList<>();
        for (Division d : Division.values()) {
            List<String> l = top.get(d);
            if (l == null || l.isEmpty()) continue;
            out.add(MembershipMessages.line("week.partial_division", "division", divisionName(d), "lista", String.join("  ", l)));
        }
        if (!out.isEmpty()) out.add(0, MembershipMessages.line("week.partial_header"));
        return out;
    }

    public static String goalReminder(long secondsToReset) {
        return MembershipMessages.line("week.goal_reminder", "tiempo", duration(secondsToReset));
    }

    public static String taxWarning(long bankTotal, long projectedTax) {
        return MembershipMessages.line("week.tax_warning", "banco", money(bankTotal), "impuesto", money(projectedTax));
    }

    public static String happyHour(long untilEpochSeconds, WeekCalendar cal, int pct) {
        String mult = pct % 100 == 0 ? String.valueOf(pct / 100) : String.format(ES, "%.1f", pct / 100.0);
        return MembershipMessages.line("week.happy_hour", "mult", mult, "hora", cal.local(untilEpochSeconds).format(HOUR));
    }

    public static String finalStretch(String clanName, List<MissionView> missions, long secondsToReset) {
        int done = 0;
        for (MissionView m : missions) if (m.target() > 0 && m.progress() >= m.target()) done++;
        return MembershipMessages.line("week.final_stretch", "clan", clanName, "hechas", done, "total", missions.size(), "tiempo", duration(secondsToReset));
    }

    /** For tests/placeholders: a "bar" of width n. */
    public static String bar(long progress, long target, int width) {
        long t = Math.max(1L, target);
        int filled = (int) Math.min(width, Math.max(0L, progress * width / t));
        return "|".repeat(filled) + ".".repeat(width - filled);
    }

}
