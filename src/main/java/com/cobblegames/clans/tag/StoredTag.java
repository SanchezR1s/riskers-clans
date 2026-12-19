package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The tag module's own envelope stored in {@code clans.tag_spec}: the structured spec plus its moderation status and what was paid for it.
 * {@code {"v":1,"status":"AUTO","spec":{...},"paidDep":0,"paidPrize":0,"refunded":false}}.
 * Status: AUTO = shown at once, in the retroactive review queue; PENDING = LEGACY (no longer produced: owner 10-24 refuses near-bad-word tags; old rows still read as grey [CLAN]);
 * APPROVED = reviewed; REJECTED/DEFAULT = grey [CLAN]; FORCED = staff set it, exempt from tier degradation.
 */
public final class StoredTag {
    public static final String AUTO = "AUTO", PENDING = "PENDING", APPROVED = "APPROVED", REJECTED = "REJECTED", FORCED = "FORCED", DEFAULT = "DEFAULT";

    public final String status;
    public final TagSpec spec;
    public final long paidDep, paidPrize;
    public final boolean refunded;

    public StoredTag(String status, TagSpec spec, long paidDep, long paidPrize, boolean refunded) {
        this.status = status;
        this.spec = TagPolicy.normalize(spec);
        this.paidDep = paidDep;
        this.paidPrize = paidPrize;
        this.refunded = refunded;
    }

    public static StoredTag defaultTag() {
        return new StoredTag(DEFAULT, TagDefaults.defaultSpec(), 0, 0, false);
    }

    /** Lenient: anything unreadable becomes the default tag. */
    public static StoredTag parse(String json) {
        if (json == null || json.isBlank()) return defaultTag();
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) return defaultTag();
            JsonObject o = el.getAsJsonObject();
            if (!o.has("spec") || !o.get("spec").isJsonObject()) return defaultTag();
            JsonObject s = o.getAsJsonObject("spec");
            TagSpec spec = new TagSpec(str(s, "text"), str(s, "emoji"), str(s, "bracket"), str(s, "color"), str(s, "effect"), str(s, "nameColor"));
            String status = o.has("status") ? o.get("status").getAsString() : APPROVED;
            return new StoredTag(status, spec, lng(o, "paidDep"), lng(o, "paidPrize"), o.has("refunded") && o.get("refunded").getAsBoolean());
        } catch (RuntimeException e) {
            return defaultTag();
        }
    }

    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("status", status);
        JsonObject s = new JsonObject();
        s.addProperty("text", spec.text());
        s.addProperty("emoji", spec.emoji());
        s.addProperty("bracket", spec.bracket());
        s.addProperty("color", spec.color());
        s.addProperty("effect", spec.effect());
        s.addProperty("nameColor", spec.nameColor());
        o.add("spec", s);
        o.addProperty("paidDep", paidDep);
        o.addProperty("paidPrize", paidPrize);
        o.addProperty("refunded", refunded);
        return o.toString();
    }

    public StoredTag withStatus(String newStatus) { return new StoredTag(newStatus, spec, paidDep, paidPrize, refunded); }

    public StoredTag withRefunded() { return new StoredTag(status, spec, paidDep, paidPrize, true); }

    /** True when the public render is the grey default [CLAN] instead of the chosen look. */
    public boolean showsDefault() { return status.equals(PENDING) || status.equals(REJECTED) || status.equals(DEFAULT); }

    public boolean inReviewQueue() { return status.equals(AUTO) || status.equals(PENDING); }

    /** Tier the leader's rank must reach to keep this selection without degradation. FORCED and default looks need nothing. */
    public int requiredTier(TagCatalog cat) {
        if (status.equals(FORCED) || showsDefault()) return 0;
        return TagPolicy.requiredTier(spec, cat);
    }

    /** The render for a given effective tier and clan state. */
    public TagRender render(int effectiveTier, com.cobblegames.clans.model.ClanState state, TagCatalog cat) {
        if (state == com.cobblegames.clans.model.ClanState.DISBANDED) return TagRender.EMPTY;
        if (showsDefault()) return TagRenderer.grey(TagDefaults.DEFAULT_TEXT, TagPolicy.DEFAULT_BRACKET, cat);
        int tier = status.equals(FORCED) ? TagPolicy.MAX_TIER : effectiveTier;
        return TagRenderer.render(spec, tier, state, cat);
    }

    private static String str(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }

    private static long lng(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsLong() : 0L; }
}
