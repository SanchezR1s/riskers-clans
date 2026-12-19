package com.cobblegames.clans.home;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.UUID;

/**
 * The clan base (/clan base fijar). Stored as one clan_meta row {@code home:<clanId>} (value VARCHAR(255), so NO schema migration: a newer
 * schema_version would turn every older node read-only). {@code server} = the node id (survival / survival2) whose world holds the point.
 * x/y/z are BLOCK coordinates (the teleport lands in the middle of the block), yaw/pitch are whole degrees. claimId/owner = the Flan top-level
 * claim the point was set in and its owner at that time; both are re-checked on every teleport.
 */
public record ClanHome(String server, String dimension, int x, int y, int z, int yaw, int pitch, UUID claimId, UUID owner) {
    public static final int MAX_JSON = 255;

    public static String key(long clanId) { return "home:" + clanId; }

    public String toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("s", server);
        o.addProperty("d", dimension);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        o.addProperty("a", yaw);
        o.addProperty("p", pitch);
        o.addProperty("c", claimId.toString());
        o.addProperty("o", owner.toString());
        return o.toString();
    }

    /** Null when the text is not a valid base (corrupt row): callers treat it as "no base". */
    public static ClanHome fromJson(String json) {
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            return new ClanHome(o.get("s").getAsString(), o.get("d").getAsString(), o.get("x").getAsInt(), o.get("y").getAsInt(),
                    o.get("z").getAsInt(), o.get("a").getAsInt(), o.get("p").getAsInt(),
                    UUID.fromString(o.get("c").getAsString()), UUID.fromString(o.get("o").getAsString()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True when this base fits the clan_meta column. A very long dimension id is the only way to overflow. */
    public boolean fits() { return toJson().length() <= MAX_JSON; }
}
