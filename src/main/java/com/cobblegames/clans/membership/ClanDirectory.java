package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Recruiting;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Pure directory logic for "/clan buscar" (design 8.4 screen 7), computed from the snapshot with no IO.
 * A clan is listed when it is ACTIVE or GRACE (a FROZEN clan has no missions or prizes, so it is not advertised), recruiting is not CLOSED
 * and it still has a free slot. Order: higher level first, then more members, then name.
 */
public final class ClanDirectory {
    private ClanDirectory() {}

    public static int pageSize() { return com.cobblegames.clans.config.LiveRules.get().directoryPageSize(); }

    public static boolean listed(ClanView v) {
        return (v.state() == ClanState.ACTIVE || v.state() == ClanState.GRACE)
                && v.recruiting() != Recruiting.CLOSED
                && v.memberCount() < v.maxSlots();
    }

    public static List<ClanView> recruiting(Collection<ClanView> all) {
        List<ClanView> out = new ArrayList<>();
        for (ClanView v : all) if (listed(v)) out.add(v);
        out.sort(Comparator.comparingInt(ClanView::level).reversed()
                .thenComparing(Comparator.comparingInt(ClanView::memberCount).reversed())
                .thenComparing(v -> v.name().toLowerCase(java.util.Locale.ROOT)));
        return out;
    }

    public static int pages(int total) { return Math.max(1, (total + pageSize() - 1) / pageSize()); }

    /** 1-based page, clamped into range. */
    public static <T> List<T> page(List<T> all, int page) {
        final int size = pageSize();
        int p = Math.min(Math.max(1, page), pages(all.size()));
        int from = (p - 1) * size;
        if (from >= all.size()) return List.of();
        return all.subList(from, Math.min(all.size(), from + size));
    }

    public static int clampPage(int total, int page) { return Math.min(Math.max(1, page), pages(total)); }
}
