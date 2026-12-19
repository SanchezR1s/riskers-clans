package com.cobblegames.clans.command;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.entity.Entity;
import net.minecraft.server.command.ServerCommandSource;

/**
 * C9: the permission nodes of the command trees, read from the live config.json {@code permissions} block on every check (one volatile read,
 * no I/O). A bad value never reaches here: validate() rejects the reload and the old nodes stay. Defaults are the nodes the mod always used.
 */
public final class PermissionNodes {
    private PermissionNodes() {}

    private static final ClansConfig.Permissions DEFAULTS = new ClansConfig.Permissions();
    private static volatile java.util.function.Supplier<ClansConfig> source = () -> { var cm = ClansMod.config(); return cm == null ? null : cm.current(); };

    /** Tests only: where the live config comes from. */
    public static void source(java.util.function.Supplier<ClansConfig> s) { source = s; }

    static ClansConfig.Permissions cur() {
        ClansConfig c = source.get();

        return c == null || c.permissions == null ? DEFAULTS : c.permissions;
    }

    public static boolean use(ServerCommandSource s) { ClansConfig.Permissions p = cur(); return Permissions.check(s, p.use, p.useDefault); }
    public static boolean admin(ServerCommandSource s) { ClansConfig.Permissions p = cur(); return Permissions.check(s, p.admin, p.adminOpLevel); }
    public static boolean admin(Entity e) { ClansConfig.Permissions p = cur(); return Permissions.check(e, p.admin, p.adminOpLevel); }

    public static boolean chatSpy(Entity e) { ClansConfig.Permissions p = cur(); return Permissions.check(e, p.chatSpy, p.chatSpyOpLevel); }
    public static boolean chatSpy(ServerCommandSource s) { ClansConfig.Permissions p = cur(); return Permissions.check(s, p.chatSpy, p.chatSpyOpLevel); }
    public static boolean chatFormat(Entity e) { ClansConfig.Permissions p = cur(); return Permissions.check(e, p.chatFormat, p.chatFormatOpLevel); }

    /** Fingerprint of the nodes, to know when the command tree must be resent to online players. */
    public static String fingerprint() { ClansConfig.Permissions p = cur(); return p.use + "|" + p.useDefault + "|" + p.admin + "|" + p.adminOpLevel; }
}
