package com.cobblegames.clans.shop;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The clan shop sells exactly what the server's block shop sells, at the same unit price: the catalogue is READ from the SkiesGUIs menus
 * (config/skiesguis/guis/&lt;prefix&gt;*.json), so there is no second price list to keep in sync. An entry is a menu item that has a
 * COMMAND_CONSOLE action {@code give %player% <item> <n>} and a CURRENCY_WITHDRAW action on the same click; unit price = amount / n, rounded
 * up, the highest of the item's clicks. Files are read by {@link #reload} on the DB thread (periodic, only when a modified time or the file
 * list changed); the server thread only does a volatile read of the resulting map. A broken file keeps the last good catalogue.
 */
public final class ShopCatalog {
    /** One sellable block. */
    public record Entry(String item, String name, long unitPrice) {}

    private static final Pattern GIVE = Pattern.compile("give %player% (\\S+) (\\d+)");
    private static final Pattern TAGS = Pattern.compile("<[^<>]*>");

    private volatile Map<String, Entry> entries = Map.of();
    private String fingerprint = "";

    public Map<String, Entry> entries() { return entries; }

    /** Accepts {@code minecraft:stone} or plain {@code stone}. */
    public Entry find(String id) {
        if (id == null) return null;
        String k = id.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return null;
        if (k.indexOf(':') < 0) k = "minecraft:" + k;
        return entries.get(k);
    }

    /** DB thread. @return true when the catalogue changed. */
    public boolean reload(Path guisDir, String prefix) {
        try {
            if (guisDir == null || prefix == null || prefix.isBlank() || !Files.isDirectory(guisDir)) return swap(Map.of(), "");
            List<Path> files = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(guisDir, p -> {
                String n = p.getFileName().toString();
                return n.startsWith(prefix) && n.endsWith(".json") && Files.isRegularFile(p);
            })) {
                for (Path p : ds) files.add(p);
            }
            Collections.sort(files);
            StringBuilder fp = new StringBuilder(prefix);
            for (Path p : files) {
                fp.append('|').append(p.getFileName()).append(':').append(Files.getLastModifiedTime(p).toMillis()).append(':').append(Files.size(p));
            }
            if (fp.toString().equals(fingerprint)) return false;
            Map<String, Entry> next = new LinkedHashMap<>();
            for (Path p : files) {
                try {
                    parseInto(Files.readString(p, StandardCharsets.UTF_8), next);
                } catch (RuntimeException broken) {
                    return false;   // half-written or invalid menu: keep the last good catalogue and try again next round
                }
            }
            return swap(next, fp.toString());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private boolean swap(Map<String, Entry> next, String fp) {
        boolean changed = !next.equals(entries);
        entries = Map.copyOf(next);
        fingerprint = fp;
        return changed;
    }

    /** Pure: adds every sellable item of one SkiesGUIs menu file. The highest unit price wins when an item shows up twice. */
    public static void parseInto(String json, Map<String, Entry> out) {
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) return;
        JsonElement items = root.getAsJsonObject().get("items");
        if (items == null || !items.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> it : items.getAsJsonObject().entrySet()) {
            if (!it.getValue().isJsonObject()) continue;
            JsonObject item = it.getValue().getAsJsonObject();
            JsonElement ca = item.get("click_actions");
            if (ca == null || !ca.isJsonObject()) continue;
            Map<String, Long> giveCount = new LinkedHashMap<>();
            Map<String, String> giveItem = new LinkedHashMap<>();
            Map<String, Long> charges = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> a : ca.getAsJsonObject().entrySet()) {
                if (!a.getValue().isJsonObject()) continue;
                JsonObject act = a.getValue().getAsJsonObject();
                String type = str(act, "type");
                String click = str(act, "click").toLowerCase(Locale.ROOT);
                if (type.equals("COMMAND_CONSOLE") && act.has("commands") && act.get("commands").isJsonArray()) {
                    for (JsonElement c : act.getAsJsonArray("commands")) {
                        if (!c.isJsonPrimitive()) continue;
                        Matcher m = GIVE.matcher(c.getAsString().trim());
                        if (!m.matches()) continue;
                        long n = Long.parseLong(m.group(2));
                        if (n <= 0) continue;
                        giveCount.put(click, n);
                        giveItem.put(click, m.group(1).toLowerCase(Locale.ROOT));
                    }
                } else if (type.equals("CURRENCY_WITHDRAW") && act.has("amount") && act.get("amount").isJsonPrimitive()) {
                    double amount = act.get("amount").getAsDouble();
                    if (amount > 0) charges.put(click, (long) Math.ceil(amount));
                }
            }
            String id = null;
            long unit = 0;
            boolean mixed = false;
            for (Map.Entry<String, Long> g : giveCount.entrySet()) {
                Long charge = charges.get(g.getKey());
                if (charge == null) continue;   // a free give is not a shop entry
                String gi = giveItem.get(g.getKey());
                if (id != null && !id.equals(gi)) { mixed = true; break; }   // one menu item giving two different things: not a plain block entry
                id = gi;
                long n = g.getValue();
                unit = Math.max(unit, (charge + n - 1) / n);
            }
            if (mixed || id == null || unit <= 0) continue;
            if (id.indexOf(':') < 0) id = "minecraft:" + id;
            String name = TAGS.matcher(str(item, "name")).replaceAll("").trim();
            if (name.isEmpty()) name = id;
            Entry prev = out.get(id);
            if (prev == null || prev.unitPrice() < unit) out.put(id, new Entry(id, name, unit));
        }
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }
}
