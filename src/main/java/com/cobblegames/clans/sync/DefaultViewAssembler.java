package com.cobblegames.clans.sync;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.tag.StoredTag;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagRenderer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Pure assembly of the immutable snapshot entries from DB rows (design 3.3). Thread-safe (the only state is a bounded parse memo).
 * Used by the sync service on the DB thread; contains no I/O.
 * <p>Conventions: maxSlots = settings.slots(level); division by level (BRONZE 1-2, SILVER 3-4, GOLD 5+); nextTax is the PROJECTED tax
 * {@code taxBase(level) + taxPerMember * max(3, members)} and 0 only while clans.tax_holiday_until is in the future. The founder season is stored there at creation
 * (TaxMath.founderHolidayEnd), so it is NOT re-derived from created_at: that second rule kept {@code /clan impuesto} at "sin impuesto" for
 * clans the engine was already charging (GRACE/FROZEN). The tax engine remains the authority when it actually charges.
 */
public final class DefaultViewAssembler implements ViewAssembler {
    private static final int MEMO_MAX = 2048;

    private final LongSupplier nowSeconds;
    private final Map<String, TagRender> renderMemo = new ConcurrentHashMap<>();

    /** @param nowSeconds DB-time clock, normally {@code DbClock::nowSeconds} */
    public DefaultViewAssembler(LongSupplier nowSeconds) { this.nowSeconds = nowSeconds; }

    @Override
    public ClanView assemble(ClanRow c, List<MemberRow> members, List<MissionRow> missions, int rankPos, ClanSettings s,
                             Map<UUID, String> leaderNames) {
        List<MemberRow> ordered = ordered(members);
        List<UUID> uuids = new ArrayList<>(ordered.size());
        for (MemberRow m : ordered) uuids.add(m.uuid());
        List<MissionView> mv = new ArrayList<>(missions == null ? 0 : missions.size());
        if (missions != null) {
            missions.stream().sorted(Comparator.comparingInt(MissionRow::slot))
                    .forEach(m -> mv.add(new MissionView(m.slot(), m.type(), m.target(), m.progress(), m.pointsPerUnit())));
        }
        String leaderName = leaderNames == null ? "" : leaderNames.getOrDefault(c.leaderUuid(), "");
        TagRender render = parseRender(c.tagRenderJson());
        if (c.state() == ClanState.FROZEN) render = TagRenderer.frozen(render);
        return new ClanView(c.id(), c.name(), render, c.state(), c.level(), c.xp(), s.slots(c.level()),
                ordered.size(), c.bankDep(), c.bankPrize(), c.leaderUuid(), leaderName, c.recruiting(), c.motto() == null ? "" : c.motto(),
                c.streak(), divisionOf(c.level()), rankPos, nextTax(c, ordered.size(), s), List.copyOf(mv), List.copyOf(uuids), c.version())
                .withTagSpec(editorSpec(c))
                .withCrown(c.weeklyEffect(), c.weeklyEffectUntil());
    }

    /** Stored spec for the tag editor; a grey default/rejected tag starts the draft without letters. */
    static TagSpec editorSpec(ClanRow c) {
        StoredTag st = StoredTag.parse(c.tagSpecJson());
        if (st.showsDefault()) return TagPolicy.normalize(new TagSpec("", "", "", "", "", st.spec.nameColor()));
        return st.spec;
    }

    @Override
    public List<PlayerClanView> playerViews(ClanRow c, List<MemberRow> members, TagRender render) {
        List<PlayerClanView> out = new ArrayList<>(members.size());
        for (MemberRow m : members) out.add(new PlayerClanView(m.uuid(), c.id(), m.role(), render, c.version(), m.joinedAt()));
        return out;
    }

    /** Leader first, then officers, then members; ties by join time then name so the order is stable across nodes. */
    public static List<MemberRow> ordered(List<MemberRow> members) {
        List<MemberRow> copy = new ArrayList<>(members);
        copy.sort(Comparator.comparingInt((MemberRow m) -> rolePriority(m.role()))
                .thenComparingLong(MemberRow::joinedAt)
                .thenComparing(m -> m.nameCache() == null ? "" : m.nameCache(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(MemberRow::uuid));
        return copy;
    }

    private static int rolePriority(ClanRole r) {
        return switch (r) { case LEADER -> 0; case OFFICER -> 1; case MEMBER -> 2; };
    }

    public static Division divisionOf(int level) {
        return Division.values()[Math.min(Division.values().length - 1, com.cobblegames.clans.config.LiveRules.divisionIndex(level))];
    }

    long nextTax(ClanRow c, int memberCount, ClanSettings s) {
        if (c.state() == ClanState.DISBANDED) return 0L;
        long now = nowSeconds.getAsLong();
        if (c.taxHolidayUntil() > now) return 0L;
        return Math.max(0L, s.taxBase(c.level()) + s.taxPerMember() * Math.max(com.cobblegames.clans.config.LiveRules.get().taxMinBilled(), memberCount));
    }

    /** Parses the stored tag_render JSON ({chat, tab, nametag, plain}); anything malformed yields EMPTY (a bad row never breaks a snapshot). */
    TagRender parseRender(String json) {
        if (json == null || json.length() < 3) return TagRender.EMPTY;
        TagRender hit = renderMemo.get(json);
        if (hit != null) return hit;
        TagRender parsed = parseRenderUncached(json);
        if (renderMemo.size() >= MEMO_MAX) renderMemo.clear();
        renderMemo.put(json, parsed);
        return parsed;
    }

    static TagRender parseRenderUncached(String json) {
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonObject()) return TagRender.EMPTY;
            JsonObject o = e.getAsJsonObject();
            String chat = str(o, "chat");
            String tab = str(o, "tab");
            String nt = o.has("nametag") ? str(o, "nametag") : str(o, "nt");
            String plain = o.has("plain") ? str(o, "plain") : str(o, "plano");
            return new TagRender(chat, tab, nt, plain);
        } catch (RuntimeException ex) {
            return TagRender.EMPTY;
        }
    }

    private static String str(JsonObject o, String key) {
        JsonElement v = o.get(key);
        if (v == null || v.isJsonNull()) return "";
        try { return v.getAsString(); } catch (RuntimeException e) { return ""; }
    }
}
