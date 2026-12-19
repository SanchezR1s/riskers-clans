package com.cobblegames.clans.chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.UUID;

/**
 * One clan chat message as it travels over Redis. {@code id} is unique per message (dedupe); {@code tag} is the clan tag in TAB legacy form
 * (so a node whose snapshot is a little behind still shows the right tag); {@code text} is already sanitised at the origin, {@code fmt} says
 * whether the sender may use {@code &} codes.
 */
public record ClanChatMessage(String id, String node, long clanId, String clanName, String tag, String tagPlain, UUID sender, String senderName,
                              String text, boolean fmt, long ts) {
    public static final int MAX_WIRE = 4096;

    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("i", id);
        o.addProperty("n", node);
        o.addProperty("c", clanId);
        o.addProperty("cn", clanName);
        o.addProperty("tg", tag);
        o.addProperty("tp", tagPlain);
        o.addProperty("u", sender.toString());
        o.addProperty("s", senderName);
        o.addProperty("m", text);
        o.addProperty("f", fmt);
        o.addProperty("t", ts);
        return o.toString();
    }

    /** @return the message, or null when the payload is malformed (never throws). */
    public static ClanChatMessage parse(String json) {
        if (json == null || json.length() > MAX_WIRE) return null;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            if (o.get("v").getAsInt() != 1) return null;
            String id = o.get("i").getAsString();
            if (id.isEmpty() || id.length() > 64) return null;
            return new ClanChatMessage(id, str(o, "n"), o.get("c").getAsLong(), str(o, "cn"), str(o, "tg"), str(o, "tp"),
                    UUID.fromString(o.get("u").getAsString()), str(o, "s"), o.get("m").getAsString(), o.get("f").getAsBoolean(), o.get("t").getAsLong());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String str(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }
}
