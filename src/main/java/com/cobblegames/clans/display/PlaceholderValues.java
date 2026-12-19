package com.cobblegames.clans.display;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.MissionView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.tag.TagDrafts;
import com.cobblegames.clans.tag.TagLook;
import com.cobblegames.clans.tag.TagService;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Pure placeholder logic: key + argument + viewer uuid to a String, reading ONLY the immutable {@link ClanSnapshot}, the settings holder and
 * the (lock-free) config. No IO, no locks, no server access, so it is safe to call from TAB / Carbon / Ceremony threads. Unknown or missing
 * data yields "" (never raw percent text); callers wrap every call in try/catch anyway.
 * Data the snapshot does not carry yet (member last seen/points, invites, requests, prizes, ranking score, unpaid weeks, rival) returns "".
 */
public final class PlaceholderValues {

    private record Directory(ClanSnapshot of, List<ClanView> list) {}

    private final SnapshotHolder snapshot;
    private final SettingsHolder settings;
    private final Supplier<ClansConfig> config;
    private final Supplier<TagService> tags;
    private final Supplier<TagDrafts> drafts;
    private final Supplier<NodeState> nodeState;
    private final LongSupplier nowSeconds;
    private final AtomicReference<Directory> directory = new AtomicReference<>();
    /** owner 10-26: tag_chat / tag_tab / tag_nt (the tag next to the NAME) only for paid ranks; see compose/RankTagGate */
    private volatile java.util.function.Predicate<UUID> nameTagAllowed = u -> true;

    public void nameTagGate(java.util.function.Predicate<UUID> allowed) { this.nameTagAllowed = allowed == null ? u -> true : allowed; }

    public PlaceholderValues(SnapshotHolder snapshot, SettingsHolder settings, Supplier<ClansConfig> config, Supplier<TagService> tags,
                             Supplier<TagDrafts> drafts, Supplier<NodeState> nodeState, LongSupplier nowSeconds) {
        this.snapshot = snapshot;
        this.settings = settings;
        this.config = config;
        this.tags = tags;
        this.drafts = drafts;
        this.nodeState = nodeState;
        this.nowSeconds = nowSeconds;
    }

    /** @param key placeholder key without the family suffix (see PlaceholderKeys) @param arg text after the first space, may be null */
    public String value(String key, String arg, UUID viewer, Function<UUID, String> names) {
        ClanSnapshot snap = snapshot.get();
        String a = arg == null ? "" : arg.trim();
        PlayerClanView pv = viewer == null ? null : snap.players().get(viewer);
        ClanView own = pv == null ? null : snap.clans().get(pv.clanId());
        switch (key) {
            // ---- tag surfaces
            case "tag_chat": return nameTagAllowed.test(viewer) ? surface(pv, a, 0) : "";
            case "tag_tab": return nameTagAllowed.test(viewer) ? surface(pv, a, 1) : "";
            case "tag_nt": {
                ClansConfig cfg = config.get();
                if (cfg != null && !cfg.nametag.enabled) return "";
                if (!nameTagAllowed.test(viewer)) return "";
                return surface(pv, a, 2);
            }
            case "tag_plain": return surface(pv, a, 3);
            case "tag_preview": return preview(viewer, pv, a);
            // ---- own clan
            case "has_clan": return pv != null && own != null ? "1" : "0";
            case "name": return own == null ? "" : own.name();
            case "level": return own == null ? "" : String.valueOf(own.level());
            case "role": return pv == null ? "" : roleEs(pv.role());
            case "state": return own == null ? "" : stateEs(own.state());
            case "motto": return own == null ? "" : own.motto();
            case "members": return own == null ? "" : String.valueOf(own.memberCount());
            case "slots": return own == null ? "" : String.valueOf(own.maxSlots());
            case "xp": return own == null ? "" : number(own.xp(), a);
            case "xp_next": {
                if (own == null) return "";
                if (own.level() >= com.cobblegames.clans.membership.MembershipRules.liveExtra().maxLevel()) return W("ph.max", "MAX");
                return number(settings.get().levelXp(own.level() + 1), a);
            }
            case "leader": return own == null ? "" : own.leaderName();
            case "recruiting": return own == null ? "" : recruitingEs(own.recruiting());
            case "streak": return own == null ? "" : String.valueOf(own.streak());
            case "division": return own == null || own.division() == null ? "" : divisionEs(own.division());
            case "rank": return own == null || own.rankPos() <= 0 ? "" : String.valueOf(own.rankPos());
            case "rival": return "";
            // ---- bank and tax
            case "bank": return own == null ? "" : number(own.bankTotal(), a);
            case "bank_dep": return own == null ? "" : number(own.bankDep(), a);
            case "bank_prize": return own == null ? "" : number(own.bankPrize(), a);
            case "tax_next": return own == null || own.nextTax() <= 0 ? "" : number(own.nextTax(), a);
            case "tax_state": return own == null ? "" : taxStateEs(own.state());
            case "unpaid_weeks": return own == null ? "" : String.valueOf(own.unpaidWeeks());
            // ---- members
            case "member_name": {
                UUID u = memberAt(own, a);
                if (u == null) return "";
                if (own != null && u.equals(own.leaderUuid()) && own.leaderName() != null && !own.leaderName().isEmpty()) return own.leaderName();
                String n = names == null ? null : names.apply(u);
                return n == null ? "" : n;
            }
            case "member_role": {
                UUID u = memberAt(own, a);
                PlayerClanView mv = u == null ? null : snap.players().get(u);
                return mv == null ? "" : roleEs(mv.role());
            }
            case "member_seen": {
                ClanView.MemberView mv = memberViewAt(own, a);
                return mv == null || mv.lastSeen() <= 0 ? "" : seenEs(mv.lastSeen());
            }
            case "member_points": {
                ClanView.MemberView mv = memberViewAt(own, a);
                return mv == null ? "" : number(mv.weekPoints(), "");
            }
            case "member_eligible": {
                ClanView.MemberView mv = memberViewAt(own, a);
                return mv == null ? "" : mv.eligible() ? W("ph.yes", "Si") : W("ph.no", "No");
            }
            // ---- missions
            case "mission_type": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : com.cobblegames.clans.mission.MissionTexts.label(m.type());
            }
            case "mission_desc": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : com.cobblegames.clans.mission.MissionTexts.description(m.type(), m.pointsPerUnit());
            }
            case "mission_target": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : number(m.target(), "");
            }
            case "mission_progress": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : number(m.progress(), "");
            }
            case "mission_pct": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : String.valueOf(pct(m));
            }
            case "mission_bar": {
                MissionView m = missionAt(own, a);
                return m == null ? "" : bar(pct(m));
            }
            // ---- ranking and directory
            case "top_name": { ClanView c = topAt(snap, a); return c == null ? "" : c.name(); }
            case "top_level": { ClanView c = topAt(snap, a); return c == null ? "" : String.valueOf(c.level()); }
            case "top_tag": { ClanView c = topAt(snap, a); return c == null || c.tag() == null ? "" : c.tag().plain(); }
            case "top_score": { ClanView c = topAt(snap, a); return c == null ? "" : number(Math.round(c.score()), ""); }
            case "dir_name": { ClanView c = dirAt(snap, a); return c == null ? "" : c.name(); }
            case "dir_members": { ClanView c = dirAt(snap, a); return c == null ? "" : c.memberCount() + "/" + c.maxSlots(); }
            case "dir_recruiting": { ClanView c = dirAt(snap, a); return c == null ? "" : recruitingEs(c.recruiting()); }
            case "dir_tag": { ClanView c = dirAt(snap, a); return c == null || c.tag() == null ? "" : c.tag().plain(); }
            // ---- social and prizes (not in the snapshot yet)
            case "invite_clan":
            case "invites":
            case "requests":
            case "prize_state":
            case "prize_kind":
            case "prize_pos":
                return "";
            // ---- tag editor locks
            case "locked_reason": return lockedReason(own, pv, a);
            case "tag_item_name": return itemText(a, "name");
            case "tag_item_lore": return itemText(a, "lore");
            case "tag_item_category": return itemText(a, "category");
            // ---- misc
            case "week_countdown": return countdown();
            case "happy_hour":
            case "eligibility":
                return "";
            case "node_state": return nodeStateEs(nodeState.get());
            default: return "";
        }
    }

    // ---------------------------------------------------------------- tag surfaces
    private static String surface(PlayerClanView pv, String arg, int which) {
        if (pv == null || pv.tag() == null) return "";
        TagRender t = pv.tag();
        String s = switch (which) {
            case 0 -> t.chat();
            case 1 -> t.tab();
            case 2 -> t.nametag();
            default -> t.plain();
        };
        if (s == null || s.isEmpty()) return "";
        TagLook look = TagLook.live();
        s = look.surface(which, s);
        // optional trailing space so TAB/Carbon formats do not print a stray gap when the player has no clan
        return arg.equalsIgnoreCase("sp") || arg.equalsIgnoreCase("space") ? s + look.space() : s;
    }

    private String preview(UUID viewer, PlayerClanView pv, String arg) {
        String mode = arg.isEmpty() ? "tab" : arg.toLowerCase(Locale.ROOT);
        TagSpec draft = viewer == null || drafts.get() == null ? null : drafts.get().get(viewer);
        if (draft == null) {
            if (pv == null || pv.tag() == null) return "";
            TagRender t = pv.tag();
            return mode.equals("chat") ? t.chat() : mode.equals("plain") ? t.plain() : t.tab();
        }
        TagService svc = tags.get();
        if (svc == null) return "";
        Result<TagRender> r = svc.preview(new Actor(viewer, "", true, false), draft);
        if (!(r instanceof Result.Ok<TagRender> ok)) return "";
        TagRender t = ok.value();
        return mode.equals("chat") ? t.chat() : mode.equals("plain") ? t.plain() : t.tab();
    }

    private String itemText(String arg, String field) {
        TagService svc = tags.get();
        if (svc == null) return "";
        String[] p = arg.trim().split("\\s+");
        return p.length < 2 ? "" : svc.itemText(p[0], p[1], field);
    }

    private String lockedReason(ClanView own, PlayerClanView pv, String arg) {
        TagService svc = tags.get();
        if (svc == null || pv == null || own == null) return "";
        int sp = arg.indexOf(' ');
        if (sp < 0) return "";
        String kind = arg.substring(0, sp);
        String id = arg.substring(sp + 1).trim();
        int sp2 = id.indexOf(' ');
        if (sp2 >= 0) id = id.substring(0, sp2);
        return unlockReasons(svc, own.id()).getOrDefault(kind + ":" + id, "");
    }

    /** unlocks() rebuilds the whole catalog list; a GUI asks for ~40 slots per render, so keep the answer for 2 s per clan. */
    private record UnlockCache(long atNanos, java.util.Map<String, String> reasons) {}

    private final java.util.concurrent.ConcurrentHashMap<Long, UnlockCache> unlockCache = new java.util.concurrent.ConcurrentHashMap<>();

    private java.util.Map<String, String> unlockReasons(TagService svc, long clanId) {
        long now = System.nanoTime();
        UnlockCache c = unlockCache.get(clanId);
        if (c != null && now - c.atNanos() < 2_000_000_000L) return c.reasons();
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (TagService.UnlockInfo u : svc.unlocks(clanId)) if (!u.unlocked()) m.put(u.kind() + ":" + u.id(), u.reasonEs());
        if (unlockCache.size() > 512) unlockCache.clear();
        unlockCache.put(clanId, new UnlockCache(now, m));
        return m;
    }

    // ---------------------------------------------------------------- indexed families
    private static int index(String arg) {
        if (arg == null || arg.isEmpty()) return -1;
        try {
            int sp = arg.indexOf(' ');
            int n = Integer.parseInt(sp < 0 ? arg : arg.substring(0, sp));
            return n >= 1 ? n - 1 : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static UUID memberAt(ClanView own, String arg) {
        int i = index(arg);
        if (own == null || i < 0 || i >= own.memberUuids().size()) return null;
        return own.memberUuids().get(i);
    }

    private static ClanView.MemberView memberViewAt(ClanView own, String arg) {
        int i = index(arg);
        if (own == null || own.members() == null || i < 0 || i >= own.members().size()) return null;
        return own.members().get(i);
    }

    /** Relative "last seen" in Spanish from epoch seconds (wall clock; the value is cosmetic). */
    private String seenEs(long lastSeenSeconds) {
        long d = Math.max(0L, nowSeconds.getAsLong() - lastSeenSeconds);
        if (d < 300) return W("ph.seen.now", "ahora");
        if (d < 3600) return W("ph.seen.min", "hace {n} min").replace("{n}", String.valueOf(d / 60));
        if (d < 86400) return W("ph.seen.hour", "hace {n} h").replace("{n}", String.valueOf(d / 3600));
        return W("ph.seen.day", "hace {n} d").replace("{n}", String.valueOf(d / 86400));
    }

    private static MissionView missionAt(ClanView own, String arg) {
        int i = index(arg);
        if (own == null || own.missions() == null || i < 0 || i >= own.missions().size()) return null;
        return own.missions().get(i);
    }

    private static ClanView topAt(ClanSnapshot snap, String arg) {
        int i = index(arg);
        if (i < 0 || i >= snap.ranking().size()) return null;
        return snap.clans().get(snap.ranking().get(i));
    }

    /** Recruiting clans: open first, then by request; larger clans first; rebuilt only when the snapshot instance changes. */
    private ClanView dirAt(ClanSnapshot snap, String arg) {
        int i = index(arg);
        if (i < 0) return null;
        Directory d = directory.get();
        if (d == null || d.of() != snap) {
            List<ClanView> l = new ArrayList<>();
            for (ClanView c : snap.clans().values()) {
                if (c.recruiting() != Recruiting.CLOSED && (c.state() == ClanState.ACTIVE || c.state() == ClanState.GRACE)) l.add(c);
            }
            l.sort(Comparator.<ClanView>comparingInt(c -> c.recruiting() == Recruiting.OPEN ? 0 : 1)
                    .thenComparing(Comparator.comparingInt(ClanView::memberCount).reversed())
                    .thenComparing(ClanView::name));
            d = new Directory(snap, List.copyOf(l));
            directory.set(d);
        }
        return i < d.list().size() ? d.list().get(i) : null;
    }

    private static int pct(MissionView m) {
        if (m.target() <= 0) return 0;
        return (int) Math.max(0, Math.min(100, m.progress() * 100 / m.target()));
    }

    static String bar(int pct) {
        int width = com.cobblegames.clans.membership.MembershipMessages.intWord("ph.bar.width", 10, 1, 40);
        int filled = Math.max(0, Math.min(width, (int) Math.round(pct * width / 100.0)));
        return W("ph.bar.full", "█").repeat(filled) + W("ph.bar.empty", "░").repeat(width - filled);
    }

    // ---------------------------------------------------------------- time
    /** Time to the next weekly close: Monday 00:10 in the configured timezone (design 6.9). */
    String countdown() {
        ZonedDateTime now = ZonedDateTime.ofInstant(Instant.ofEpochSecond(nowSeconds.getAsLong()), zone());
        int delay = com.cobblegames.clans.config.LiveRules.get().weekCloseDelayMin();   // weekCloseDelayMinutes, default 10 = Monday 00:10
        ZonedDateTime next = now.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
                .toLocalDate().atStartOfDay(zone()).plusMinutes(delay);
        if (!next.isAfter(now)) next = now.with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.MONDAY)).toLocalDate().atStartOfDay(zone()).plusMinutes(delay);
        return duration(Duration.between(now, next).getSeconds());
    }

    static String duration(long seconds) {
        long s = Math.max(0, seconds);
        long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
        return W("ph.countdown", "{d}d {h}h {m}m").replace("{d}", String.valueOf(d))
                .replace("{h}", String.format(Locale.ROOT, "%02d", h)).replace("{m}", String.format(Locale.ROOT, "%02d", m));
    }

    private ZoneId zone() {
        try {
            ClansConfig c = config.get();
            return ZoneId.of(c == null ? "America/Santiago" : c.timezone);
        } catch (RuntimeException e) {
            return ZoneId.of("America/Santiago");
        }
    }

    // ---------------------------------------------------------------- formatting (Spanish)
    /** 12.500 style grouping; the argument "raw" returns the plain integer. */
    static String number(long n, String arg) {
        if ("raw".equalsIgnoreCase(arg)) return String.valueOf(n);
        String s = String.valueOf(Math.abs(n));
        String sep = W("ph.thousands_sep", ".");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) sb.append(sep);
            sb.append(s.charAt(i));
        }
        return (n < 0 ? "-" : "") + sb;
    }

    static String pretty(String enumName) {
        String s = enumName.toLowerCase(Locale.ROOT).replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Catalogue word (volatile map read, no IO: safe on TAB / Carbon threads). */
    private static String W(String key, String fallback) { return com.cobblegames.clans.membership.MembershipMessages.word(key, fallback); }

    private static String lc(Enum<?> e) { return e.name().toLowerCase(Locale.ROOT); }

    static String roleEs(ClanRole r) {
        return W("ph.role." + lc(r), switch (r) { case LEADER -> "Líder"; case OFFICER -> "Oficial"; case MEMBER -> "Miembro"; });
    }

    static String stateEs(ClanState s) {
        return W("ph.state." + lc(s), switch (s) { case ACTIVE -> "Activo"; case GRACE -> "En gracia"; case FROZEN -> "Congelado"; case DISBANDED -> "Disuelto"; });
    }

    static String taxStateEs(ClanState s) {
        return W("ph.taxstate." + lc(s), switch (s) { case ACTIVE -> "Al día"; case GRACE -> "Pago pendiente"; case FROZEN -> "Congelado"; case DISBANDED -> ""; });
    }

    static String recruitingEs(Recruiting r) {
        if (r == null) return "";
        return W("ph.recruiting." + lc(r), switch (r) { case OPEN -> "Abierto"; case REQUEST -> "Por solicitud"; case CLOSED -> "Cerrado"; });
    }

    static String divisionEs(com.cobblegames.clans.model.Division d) { return com.cobblegames.clans.membership.MembershipMessages.division(d); }

    static String nodeStateEs(NodeState s) {
        if (s == null) return "";
        return W("ph.nodestate." + lc(s), switch (s) {
            case BOOTING -> "Iniciando"; case READY -> "Listo"; case DB_DOWN -> "Sin conexión"; case READ_ONLY -> "Solo lectura"; case DISABLED -> "Desactivado";
        });
    }
}
