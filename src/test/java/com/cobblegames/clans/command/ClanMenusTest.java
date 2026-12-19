package com.cobblegames.clans.command;

import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.node.NodeMode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClanMenusTest {
    private static ClanView clan(ClanState s) {
        return new ClanView(1, "Pruebas", TagRender.EMPTY, s, 1, 0, 10, 1, 0, 0, UUID.randomUUID(), "L", null, "", 0, null, 0, 0,
                List.of(), List.of(), 1);
    }

    private static PlayerClanView me(ClanRole r) { return new PlayerClanView(UUID.randomUUID(), 1, r, TagRender.EMPTY, 1); }

    @Test
    void choosesByStateRoleAndNode() {
        assertEquals("clan_sin_clan", ClanMenus.choose(NodeMode.FULL, null, null));
        assertEquals("clan_menu_lider", ClanMenus.choose(NodeMode.FULL, me(ClanRole.LEADER), clan(ClanState.ACTIVE)));
        assertEquals("clan_menu_miembro", ClanMenus.choose(NodeMode.FULL, me(ClanRole.OFFICER), clan(ClanState.GRACE)));
        assertEquals("clan_menu_miembro", ClanMenus.choose(NodeMode.FULL, me(ClanRole.MEMBER), clan(ClanState.ACTIVE)));
        assertEquals("clan_menu_congelado", ClanMenus.choose(NodeMode.FULL, me(ClanRole.LEADER), clan(ClanState.FROZEN)));
        assertEquals("clan_menu_display", ClanMenus.choose(NodeMode.DISPLAY, me(ClanRole.LEADER), clan(ClanState.ACTIVE)));
        assertEquals("clan_menu_display", ClanMenus.choose(NodeMode.DISPLAY_MENU, me(ClanRole.MEMBER), clan(ClanState.FROZEN)));
        assertEquals("clan_sin_clan", ClanMenus.choose(NodeMode.DISPLAY, null, null));
    }

    @Test
    void scriptNameFollowsTheGuiId() {
        assertEquals("clan_open_clan_menu_lider", ClanMenus.scriptFor("clan_menu_lider"));
    }
}
