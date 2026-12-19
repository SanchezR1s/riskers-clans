package com.cobblegames.clans.compose;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * {@code <config>/RiskersClans/state/composer_owned.json}: {@code {"<uuid>": [newest written nickname, ...]}}. Lives in a
 * sub-folder because the config hash and the auto-reload watcher list the {@code .json} files of the config folder itself. Written
 * atomically (temp file + move). A missing file is an empty record; a corrupt one throws (the service then keeps running without ownership,
 * i.e. it clears nothing, never the other way round).
 */
public final class FileOwnershipStore implements OwnershipStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;

    public FileOwnershipStore(Path file) { this.file = file; }

    public static Path defaultFile(Path configDir) { return configDir.resolve("state").resolve("composer_owned.json"); }

    @Override
    public synchronized String quarantine() throws Exception {
        if (!Files.exists(file)) return null;
        Path aside = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
        Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
        return aside.toString();
    }

    @Override
    public synchronized Map<UUID, NicknameComposerService.Owned> load() throws Exception {
        Map<UUID, NicknameComposerService.Owned> out = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) return out;
        JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
        if (!root.isJsonObject()) throw new IllegalStateException("composer_owned.json: no es un objeto");
        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject().entrySet()) {
            UUID u;
            try {
                u = UUID.fromString(e.getKey());
            } catch (IllegalArgumentException bad) {
                continue;
            }
            if (!e.getValue().isJsonArray()) continue;
            java.util.List<String> w = new java.util.ArrayList<>();
            for (JsonElement x : e.getValue().getAsJsonArray()) if (x.isJsonPrimitive()) w.add(x.getAsString());
            if (!w.isEmpty()) out.put(u, new NicknameComposerService.Owned(w));
        }
        return out;
    }

    @Override
    public synchronized void save(Map<UUID, NicknameComposerService.Owned> owned) throws Exception {
        JsonObject root = new JsonObject();
        for (var e : owned.entrySet()) {
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            for (String w : e.getValue().written()) arr.add(w);
            root.add(e.getKey().toString(), arr);
        }
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
