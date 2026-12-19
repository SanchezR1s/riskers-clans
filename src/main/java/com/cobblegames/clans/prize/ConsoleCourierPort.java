package com.cobblegames.clans.prize;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.peer.CourierPort;
import com.cobblegames.clans.peer.CourierResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandOutput;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Runs the Courier console command ({@code config courier.sendCommand}, default "mailadmin preset send {preset} permission {node}") as the server
 * console with a capturing CommandOutput. ONE recipient per call (the LP node is per player). The command is posted to the server thread; the
 * future completes OFF the server thread after a short settle delay, parsing the captured output:
 * <ul>
 *   <li>"Sent preset X to 1 players" is SENT</li>
 *   <li>a limit/rate/cooldown line is LIMIT (to DEFERRED)</li>
 *   <li>"to 0 players", unknown command, errors are FAILED (a definite no-send; "0 players" means the target is not online)</li>
 *   <li>anything else, or no output at all, is UNKNOWN (to UNCERTAIN, never auto-resent)</li>
 * </ul>
 * Constructed reflectively by PeerLoader (no-arg constructor); reads the live config on every call.
 */
public final class ConsoleCourierPort implements CourierPort {
    static final long SETTLE_MS = 1_500L;




    @Override
    public boolean available() {
        ClansConfig cfg = ClansMod.config() == null ? null : ClansMod.config().current();
        if (cfg == null || !cfg.courier.enabled) return false;
        MinecraftServer server = MainThread.server();
        if (server == null) return false;
        try {
            String first = firstToken(cfg.courier.sendCommand);
            return !first.isEmpty() && server.getCommandManager().getDispatcher().getRoot().getChild(first) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public CompletableFuture<CourierResult> sendPreset(String preset, String lpNode) {
        CompletableFuture<CourierResult> result = new CompletableFuture<>();
        ClansConfig cfg = ClansMod.config() == null ? null : ClansMod.config().current();
        if (cfg == null || !cfg.courier.enabled) {
            result.complete(new CourierResult(CourierResult.Status.FAILED, "courier disabled"));
            return result;
        }
        String command = buildCommand(cfg.courier.sendCommand, preset, lpNode);
        if (command == null) {
            result.complete(new CourierResult(CourierResult.Status.FAILED, "invalid preset or node"));
            return result;
        }
        List<String> lines = new CopyOnWriteArrayList<>();
        MainThread.post(() -> {
            try {
                MinecraftServer server = MainThread.server();
                if (server == null) {
                    result.complete(new CourierResult(CourierResult.Status.FAILED, "no server"));
                    return;
                }
                CommandOutput out = new CommandOutput() {
                    @Override public void sendMessage(Text message) { lines.add(message.getString()); }
                    @Override public boolean shouldReceiveFeedback() { return true; }
                    @Override public boolean shouldTrackOutput() { return true; }
                    @Override public boolean shouldBroadcastConsoleToOps() { return false; }
                };
                ServerCommandSource source = server.getCommandSource().withOutput(out).withLevel(4);
                server.getCommandManager().executeWithPrefix(source, command);
            } catch (Throwable t) {
                lines.add("exception: " + t);
            }
            // The command may report from another thread a moment later: settle, then parse (completion happens off the server thread).
            CompletableFuture.delayedExecutor(cfg.courier.parse.settleMs, TimeUnit.MILLISECONDS).execute(() -> result.complete(parse(lines, cfg.courier.parse)));
        });
        return result;
    }

    // ------------------------------------------------------------------ pure helpers (unit tested)

    /** Substitutes {preset} and {node}; both must be plain tokens (no spaces, no command separators). Returns null when unsafe. */
    static String buildCommand(String template, String preset, String node) {
        if (template == null || !safeToken(preset) || !safeToken(node)) return null;
        String t = template.trim();
        if (t.startsWith("/")) t = t.substring(1);
        return t.replace("{preset}", preset).replace("{node}", node);
    }

    static boolean safeToken(String s) {
        if (s == null || s.isEmpty() || s.length() > 128) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-' || c == ':';
            if (!ok) return false;
        }
        return true;
    }

    static String firstToken(String template) {
        if (template == null) return "";
        String t = template.trim();
        if (t.startsWith("/")) t = t.substring(1);
        int sp = t.indexOf(' ');
        return sp < 0 ? t : t.substring(0, sp);
    }

    static CourierResult parse(List<String> lines) { return parse(lines, new ClansConfig.Parse()); }

    static CourierResult parse(List<String> lines, ClansConfig.Parse pc) {
        String joined = String.join(" | ", lines);
        String lower = joined.toLowerCase(Locale.ROOT);
        if (pc.sent().matcher(joined).find()) return new CourierResult(CourierResult.Status.SENT, joined);
        if (pc.limit().matcher(joined).find()) {
            return new CourierResult(CourierResult.Status.LIMIT, joined);
        }
        if (pc.zero().matcher(joined).find() || lower.contains("unknown") || lower.contains("incorrect argument") || lower.contains("not found")
                || lower.contains("no such") || lower.contains("exception")) {
            return new CourierResult(CourierResult.Status.FAILED, joined);
        }
        return new CourierResult(CourierResult.Status.UNKNOWN, joined);
    }
}
