package com.cobblegames.clans.menus;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.command.MenusConfig;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.node.MainThread;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Renders the jar templates + the owner's texts into config/ceremony/guis/clan_*.conf (Ceremony's own boot load finds them there) and, when reload is not "none",
 * mirrors the same files into a clans-only folder ({@code render.reloadDir}, default config/RiskersClans/ceremony_guis) that the re-register script loads, so the
 * one-off main-thread read covers ONLY the clan menus, never ArcPhone's or any other mod's. Both writes are atomic, on the DB executor and only on change.
 * Tells Ceremony to re-register them. All our
 * IO runs on the DB executor. Server-thread cost of the re-register: {@code reload=command} = one console command; {@code reload=watcher} = Ceremony itself
 * runs the script on the server thread and its loadDirectory reads + parses the clan confs of the clans-only reloadDir (13 files) ONCE per re-render (not per tick; only when a conf
 * changed or staff ran /clanadmin menus render). A conf is written
 * atomically and only when its content changed; nothing is written when Ceremony is absent or {@code menus.json render.enabled} is false.
 *
 * <p>Re-register ({@code render.reload}): "watcher" writes scripts/{reloadScript}.js (a one-shot Ceremony's file watcher runs once; the content carries
 * a nonce so every re-render counts as a changed file); "command" dispatches {@code render.reloadCommand}; "none" leaves it to staff.
 */
public final class MenuConfRenderer {
    public record Outcome(boolean skipped, String reason, int written, int unchanged, int failed, String reload, List<String> failures) {
        static Outcome skip(String why) { return new Outcome(true, why, 0, 0, 0, "", List.of()); }

        /** One Spanish report line (starts with OK / AVISO / ERROR like the other reload lines). */
        public String line() {
            if (skipped) return (reason.startsWith("menus_text_es.json invalido") ? "AVISO" : "OK") + " menus_render: " + reason;
            String base = "menus_render: " + written + " escritos, " + unchanged + " sin cambios" + (failed > 0 ? ", " + failed + " con error (" + String.join("; ", failures) + ")" : "")
                    + (reload.isEmpty() ? "" : ", Ceremony: " + reload);
            return (failed > 0 ? "ERROR " : reload.startsWith("AVISO") ? "AVISO " : "OK ") + base;
        }
    }

    private final Path root;
    private final Supplier<MenusConfig> cfg;
    private final Supplier<MenusText.Loaded> texts;
    private final Supplier<ClanSettings> settings;
    private final BooleanSupplier ceremonyPresent;
    private final Consumer<String> consoleDispatch;
    private final Consumer<Set<String>> verifiedSink;

    private String lastKey = "";
    private volatile String textsInvalid;
    /** The last re-register could not be requested (script write failed): the next render asks again even if no conf changed. */
    private boolean reregisterPending;
    private MenusText.Loaded usedKeysFor;
    private Set<String> usedKeys = Set.of();

    /** @param root the server directory (parent of config/ and scripts/) */
    public MenuConfRenderer(Path root, Supplier<MenusConfig> cfg, Supplier<MenusText.Loaded> texts, Supplier<ClanSettings> settings,
                            BooleanSupplier ceremonyPresent, Consumer<String> consoleDispatch, Consumer<Set<String>> verifiedSink) {
        this.root = root;
        this.cfg = cfg;
        this.texts = texts;
        this.settings = settings;
        this.ceremonyPresent = ceremonyPresent;
        this.consoleDispatch = consoleDispatch;
        this.verifiedSink = verifiedSink;
    }

    /** Server directory from config/RiskersClans (null when the layout is unexpected). */
    public static Path serverRoot(Path configDir) {
        return configDir.getParent() == null ? null : configDir.getParent().getParent();
    }

    /** Console dispatch used in production (server thread, one command, no IO). */
    public static void dispatchOnMain(String command) {
        MainThread.post(() -> {
            var s = MainThread.server();
            if (s == null) return;
            try { s.getCommandManager().executeWithPrefix(s.getCommandSource().withSilent(), command); }
            catch (RuntimeException e) { ClansMod.LOGGER.warn("[RiskersClans] reloadCommand fallo: {}", e.toString()); }
        });
    }

    /** Boot: menus_text_es.json was rejected. Nothing is rendered (the confs on disk keep the owner's last good texts) until a reload succeeds. */
    public void markTextsInvalid(String why) { textsInvalid = why == null ? "error desconocido" : why; }

    /** DB thread. After a successful /clanadmin recargar (so the texts are valid now): always re-checks every file (self-heals a deleted conf). */
    public List<String> reloadLines() {
        textsInvalid = null;
        try { return List.of(render(true, false).line()); }
        catch (RuntimeException e) { return List.of("ERROR menus_render: " + e); }
    }

    /** DB thread. A SETTINGS event published new numbers: render only when a {{s:}} value changed. Never throws. */
    public void onSettings() {
        try {
            Outcome o = render(false, false);
            if (!o.skipped()) ClansMod.LOGGER.info("[RiskersClans] {}", o.line());
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] menus_render fallo: {}", e.toString());
        }
    }

    private String fingerprint(MenusConfig c, MenusText.Loaded t, ClanSettings s) {
        if (usedKeysFor != t) {
            Set<String> keys = new LinkedHashSet<>();
            for (String tpl : MenuTemplates.templates().values()) keys.addAll(MenuRenderer.settingKeys(tpl));
            for (String v : t.texts().values()) keys.addAll(MenuRenderer.settingKeys(v));
            usedKeys = keys;
            usedKeysFor = t;
        }
        StringBuilder b = new StringBuilder();
        b.append(System.identityHashCode(c)).append('|').append(System.identityHashCode(t)).append('|').append(com.cobblegames.clans.xp.LiveXpState.effective());
        for (String k : usedKeys) b.append('|').append(k).append('=').append(s.str(k));
        return b.toString();
    }

    /**
     * DB thread only (disk IO).
     * @param force skip the "nothing changed" shortcut and re-check every file
     * @param reregisterAlways ask Ceremony to re-register even when no file changed (/clanadmin menus render)
     */
    public synchronized Outcome render(boolean force, boolean reregisterAlways) {
        MenusConfig c = cfg.get();
        MenusConfig.Render r = c.render();
        if (!c.enabled() || !r.enabled()) return Outcome.skip("desactivado (menus.json render.enabled)");
        if (root == null) return Outcome.skip("ruta del servidor desconocida");
        if (!ceremonyPresent.getAsBoolean()) return Outcome.skip("Ceremony ausente: no se escribe nada");
        String bad = textsInvalid;
        if (bad != null) return Outcome.skip("menus_text_es.json invalido, no se toca ningun menu hasta corregirlo y hacer /clanadmin recargar (" + bad + ")");
        MenusText.Loaded t = texts.get();
        ClanSettings s = settings.get();
        String key = fingerprint(c, t, s);
        if (!force && key.equals(lastKey)) return Outcome.skip("sin cambios");

        Path dir = root.resolve(r.targetDir());
        int written = 0, unchanged = 0, mirrorWritten = 0;
        boolean mirror = !"none".equals(r.reload());
        Path mdir = root.resolve(r.reloadDir());
        List<String> failures = new ArrayList<>();
        StringBuilder all = new StringBuilder();
        List<String> okIds = new ArrayList<>();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            return new Outcome(false, "", 0, 0, 1, "", List.of("no se pudo crear " + r.targetDir()));
        }
        for (Map.Entry<String, String> e : MenuTemplates.templates().entrySet()) {
            String id = e.getKey();
            if (!r.wants(id)) continue;
            try {
                String body = MenuRenderer.render(e.getValue(), t.texts(), s, com.cobblegames.clans.xp.LiveXpState.effective());
                all.append(id).append('\n').append(body);
                okIds.add(id);
                Path f = dir.resolve(id + ".conf");
                String old = Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
                if (body.equals(old)) unchanged++;
                else { ConfigManager.writeAtomic(f, body); written++; }
                if (mirror) {
                    Files.createDirectories(mdir);
                    Path m = mdir.resolve(id + ".conf");
                    String mold = Files.exists(m) ? Files.readString(m, StandardCharsets.UTF_8) : null;
                    if (!body.equals(mold)) { ConfigManager.writeAtomic(m, body); mirrorWritten++; }
                }
            } catch (MenuRenderer.RenderException | IOException ex) {
                failures.add(id + ": " + ex.getMessage());
            }
        }
        if (mirror) mirrorWritten += pruneMirror(mdir, okIds);
        List<String> notes = new ArrayList<>();
        try { verifiedSink.accept(MenusConfig.verify(root, c, notes)); } catch (RuntimeException ignored) { /* the old verified set stays */ }
        String reload = "";
        if (failures.isEmpty() && (written > 0 || mirrorWritten > 0 || reregisterAlways || reregisterPending) && !okIds.isEmpty()) {
            reload = reregister(r, okIds, sha1(all.toString()), reregisterAlways);
            reregisterPending = reload.startsWith("AVISO");
        }
        if (mirror) {
            String foreign = foreignInMirror(mdir);
            if (foreign != null) {
                String w = "AVISO la carpeta espejo " + r.reloadDir() + " contiene un archivo ajeno (" + foreign + "): el script de recarga se negara a cargar; quitalo";
                reload = reload.isEmpty() ? w : reload + "; " + w;
            }
        }
        if (failures.isEmpty() && !reregisterPending) lastKey = key;
        return new Outcome(false, "", written, unchanged, failures.size(), reload, failures);
    }

    /** The mirror holds ONLY the rendered clan confs: drops clan_*.conf left over from a narrower {@code ids}. Anything else in it is left alone (the script refuses to load such a folder). */
    private static int pruneMirror(Path mdir, List<String> keep) {
        int n = 0;
        if (!Files.isDirectory(mdir)) return 0;
        try (var st = Files.list(mdir)) {
            for (Path p : (Iterable<Path>) st::iterator) {
                String name = p.getFileName().toString();
                boolean tmp = name.startsWith("clan_") && name.endsWith(".conf.tmp"); // leftover of an interrupted writeAtomic
                if (tmp || (name.startsWith("clan_") && name.endsWith(".conf") && !keep.contains(name.substring(0, name.length() - 5)))) {
                    try { Files.deleteIfExists(p); n++; } catch (IOException ignored) { /* retried on the next render */ }
                }
            }
        } catch (IOException ignored) { /* best effort */ }
        return n;
    }

    /** First file in the mirror that is not clan_*.conf (the reload script refuses to load such a folder), or null. Runs on the DB thread. */
    private static String foreignInMirror(Path mdir) {
        if (!Files.isDirectory(mdir)) return null;
        try (var st = Files.list(mdir)) {
            for (Path p : (Iterable<Path>) st::iterator) {
                String name = p.getFileName().toString();
                if (!(name.startsWith("clan_") && name.endsWith(".conf"))) return name;
            }
        } catch (IOException ignored) { /* best effort */ }
        return null;
    }

    private String reregister(MenusConfig.Render r, List<String> ids, String hash, boolean stamp) {
        switch (r.reload()) {
            case "watcher" -> {
                try {
                    String tpl = resource("/menus/reload.js.tpl");
                    StringBuilder idList = new StringBuilder("[");
                    for (int i = 0; i < ids.size(); i++) idList.append(i > 0 ? ", " : "").append('"').append(ids.get(i)).append('"');
                    idList.append(']');
                    String js = tpl.replace("@NONCE@", hash.substring(0, 12) + (stamp ? "-" + Long.toString(System.currentTimeMillis(), 36) : ""))
                            .replace("@DIR@", r.reloadDir().replace("\\", "\\\\").replace("\"", "\\\"")).replace("@IDS@", idList);
                    Path script = root.resolve("scripts").resolve(r.reloadScript() + ".js");
                    Files.createDirectories(script.getParent());
                    String old = Files.exists(script) ? Files.readString(script, StandardCharsets.UTF_8) : null;
                    if (js.equals(old)) return "script al dia";
                    ConfigManager.writeAtomic(script, js);
                    return "watcher (scripts/" + r.reloadScript() + ".js)";
                } catch (IOException e) {
                    return "AVISO no se pudo escribir el script (" + e.getMessage() + ")";
                }
            }
            case "command" -> {
                consoleDispatch.accept(r.reloadCommand());
                return "comando enviado";
            }
            default -> {
                return "sin recarga automatica (render.reload=none)";
            }
        }
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = MenuConfRenderer.class.getResourceAsStream(name)) {
            if (in == null) throw new IOException("falta el recurso " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    static String sha1(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
