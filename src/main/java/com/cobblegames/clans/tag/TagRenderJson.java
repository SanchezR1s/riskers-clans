package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.TagRender;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Wire format of {@code clans.tag_render}: {@code {"chat":"..","tab":"..","nametag":"..","plain":".."}}. The sync ViewAssembler reads it with {@link #fromJson}. */
public final class TagRenderJson {
    private TagRenderJson() {}

    public static String toJson(TagRender r) {
        JsonObject o = new JsonObject();
        o.addProperty("chat", r.chat());
        o.addProperty("tab", r.tab());
        o.addProperty("nametag", r.nametag());
        o.addProperty("plain", r.plain());
        return o.toString();
    }

    /** Lenient: empty/garbage yields {@link TagRender#EMPTY}, never throws. */
    public static TagRender fromJson(String json) {
        if (json == null || json.isBlank()) return TagRender.EMPTY;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) return TagRender.EMPTY;
            JsonObject o = el.getAsJsonObject();
            return new TagRender(s(o, "chat"), s(o, "tab"), s(o, "nametag"), s(o, "plain"));
        } catch (RuntimeException e) {
            return TagRender.EMPTY;
        }
    }

    private static String s(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }
}
