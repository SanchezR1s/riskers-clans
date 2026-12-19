package com.cobblegames.clans.display;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.MissionView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlaceholderValuesTest {
    private static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID MEMBER = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-0000000000ff");

    private final ClansConfig cfg = new ClansConfig();
    private final SnapshotHolder holder = new SnapshotHolder();

    private PlaceholderValues values(long nowSeconds) {
        return new PlaceholderValues(holder, new SettingsHolder(), () -> cfg, () -> null, () -> null, () -> NodeState.READY, () -> nowSeconds);
    }

    private ClanView clan(long id, String name, int members, Recruiting rec) {
        return new ClanView(id, name, new TagRender("<#ff5555>[" + name + "]</#ff5555>", "&#FF5555[" + name + "]", "&#FF5555[" + name + "]", "[" + name + "]"),
                ClanState.ACTIVE, 3, 4500L, 20, members, 10_000L, 2_500L, LEADER, "Risker", rec, "Vamos",
                2, Division.SILVER, 4, 1_800_000_000L,
                List.of(new MissionView(1, MissionType.GRAN_META, 100, 35, 1), new MissionView(2, MissionType.CAPTURADORES, 0, 0, 1)),
                List.of(LEADER, MEMBER), 9L);
    }

    private void publish() {
        ClanView a = clan(1, "Rockets", 12, Recruiting.OPEN);
        ClanView b = clan(2, "Aqua", 20, Recruiting.REQUEST);
        ClanView c = clan(3, "Cerrado", 5, Recruiting.CLOSED);
        TagRender t = a.tag();
        holder.publish(new ClanSnapshot(
                Map.of(LEADER, new PlayerClanView(LEADER, 1, ClanRole.LEADER, t, 9L), MEMBER, new PlayerClanView(MEMBER, 1, ClanRole.MEMBER, t, 9L)),
                Map.of(1L, a, 2L, b, 3L, c), Map.of("ROCKETS", 1L), List.of(2L, 1L, 3L), 5L, 1L, false));
    }

    @Test
    void tagSurfacesComeFromTheSnapshotAndEmptyWhenNoClan() {
        publish();
        PlaceholderValues v = values(1_800_000_000L);
        assertEquals("<#ff5555>[Rockets]</#ff5555>", v.value("tag_chat", null, LEADER, null));
        assertEquals("&#FF5555[Rockets]", v.value("tag_tab", null, MEMBER, null));
        assertEquals("&#FF5555[Rockets]", v.value("tag_nt", "", MEMBER, null));
        assertEquals("[Rockets]", v.value("tag_plain", null, LEADER, null));
        assertEquals("&#FF5555[Rockets] ", v.value("tag_tab", "sp", LEADER, null));
        assertEquals("", v.value("tag_tab", "sp", STRANGER, null), "no trailing space without a clan");
        assertEquals("", v.value("tag_chat", null, null, null));
    }

    @Test
    void nameSurfacesOnlyForPaidRanks() {
        publish();
        PlaceholderValues v = values(0);
        v.nameTagGate(LEADER::equals);
        assertEquals("&#FF5555[Rockets] ", v.value("tag_tab", "sp", LEADER, null));
        assertEquals("", v.value("tag_tab", "sp", MEMBER, null));
        assertEquals("", v.value("tag_nt", "sp", MEMBER, null));
        assertEquals("", v.value("tag_chat", null, MEMBER, null));
        assertEquals("[Rockets]", v.value("tag_plain", null, MEMBER, null), "menus keep showing the clan tag");
    }

    @Test
    void nametagEmergencySwitch() {
        publish();
        cfg.nametag.enabled = false;
        PlaceholderValues v = values(0);
        assertEquals("", v.value("tag_nt", null, LEADER, null));
        assertFalse(v.value("tag_tab", null, LEADER, null).isEmpty());
    }

    @Test
    void ownClanFields() {
        publish();
        PlaceholderValues v = values(0);
        assertEquals("1", v.value("has_clan", null, LEADER, null));
        assertEquals("0", v.value("has_clan", null, STRANGER, null));
        assertEquals("Rockets", v.value("name", null, LEADER, null));
        assertEquals("3", v.value("level", null, LEADER, null));
        assertEquals("L\u00EDder", v.value("role", null, LEADER, null));
        assertEquals("Miembro", v.value("role", null, MEMBER, null));
        assertEquals("Activo", v.value("state", null, LEADER, null));
        assertEquals("12.500", v.value("bank", null, LEADER, null));
        assertEquals("12500", v.value("bank", "raw", LEADER, null));
        assertEquals("10.000", v.value("bank_dep", null, LEADER, null));
        assertEquals("2.500", v.value("bank_prize", null, LEADER, null));
        assertEquals("12", v.value("members", null, LEADER, null));
        assertEquals("20", v.value("slots", null, LEADER, null));
        assertEquals("Plata", v.value("division", null, LEADER, null));
        assertEquals("4", v.value("rank", null, LEADER, null));
        assertEquals("Abierto", v.value("recruiting", null, LEADER, null));
        assertEquals("Al d\u00EDa", v.value("tax_state", null, LEADER, null));
        assertEquals("14.000", v.value("xp_next", null, LEADER, null), "cumulative xp for level 4 comes from clan_settings");
        assertEquals("", v.value("name", null, STRANGER, null));
        assertEquals("", v.value("level", null, null, null));
    }

    @Test
    void indexedFamilies() {
        publish();
        PlaceholderValues v = values(0);
        assertEquals("Risker", v.value("member_name", "1", LEADER, u -> "x"));
        assertEquals("Bob", v.value("member_name", "2", LEADER, u -> "Bob"));
        assertEquals("", v.value("member_name", "3", LEADER, u -> "Bob"));
        assertEquals("", v.value("member_name", "0", LEADER, u -> "Bob"));
        assertEquals("", v.value("member_name", "zz", LEADER, u -> "Bob"));
        assertEquals("Miembro", v.value("member_role", "2", LEADER, null));

        assertEquals("Gran meta", v.value("mission_type", "1", LEADER, null));
        assertEquals("100", v.value("mission_target", "1", LEADER, null));
        assertEquals("35", v.value("mission_progress", "1", LEADER, null));
        assertEquals("35", v.value("mission_pct", "1", LEADER, null));
        assertEquals("\u2588\u2588\u2588\u2588\u2591\u2591\u2591\u2591\u2591\u2591", v.value("mission_bar", "1", LEADER, null));
        assertEquals("0", v.value("mission_pct", "2", LEADER, null), "zero target does not divide");
        assertEquals("", v.value("mission_type", "3", LEADER, null));

        assertEquals("Aqua", v.value("top_name", "1", LEADER, null));
        assertEquals("Rockets", v.value("top_name", "2", LEADER, null));
        assertEquals("[Aqua]", v.value("top_tag", "1", LEADER, null));
        assertEquals("", v.value("top_name", "9", LEADER, null));

        // directory: recruiting only (no CLOSED), OPEN before REQUEST
        assertEquals("Rockets", v.value("dir_name", "1", STRANGER, null));
        assertEquals("Aqua", v.value("dir_name", "2", STRANGER, null));
        assertEquals("", v.value("dir_name", "3", STRANGER, null));
        assertEquals("12/20", v.value("dir_members", "1", STRANGER, null));
        assertEquals("Por solicitud", v.value("dir_recruiting", "2", STRANGER, null));
    }

    @Test
    void unknownKeysAndMissingDataAreEmptyNeverRawText() {
        publish();
        PlaceholderValues v = values(0);
        for (String k : new String[]{"nope", "invites", "requests", "prize_state", "member_points", "rival", "locked_reason"}) {
            assertEquals("", v.value(k, "1", LEADER, null), k);
        }
        // an empty snapshot answers too
        PlaceholderValues empty = new PlaceholderValues(new SnapshotHolder(), new SettingsHolder(), () -> cfg, () -> null, () -> null, () -> NodeState.BOOTING, () -> 0);
        assertEquals("", empty.value("tag_tab", null, LEADER, null));
        assertEquals("0", empty.value("has_clan", null, LEADER, null));
        assertEquals("Iniciando", empty.value("node_state", null, LEADER, null));
    }

    @Test
    void everyKeyOfPlaceholderKeysIsRegistered() {
        List<String> keys = PlaceholderKeyList.all();
        assertTrue(keys.contains("tag_chat") && keys.contains("tag_tab") && keys.contains("tag_nt") && keys.contains("tag_plain"));
        assertTrue(keys.contains("member_name") && keys.contains("top_name") && keys.contains("locked_reason") && keys.contains("tag_preview"));
        assertFalse(keys.contains("NAMESPACE") || keys.contains("riskers_clans"));
        assertEquals(keys.size(), keys.stream().distinct().count());
        // every registered key answers without throwing
        publish();
        PlaceholderValues v = values(1_800_000_000L);
        for (String k : keys) assertNotNull(v.value(k, "1", LEADER, u -> "n"), k);
    }

    @Test
    void numbersAndCountdownFormat() {
        assertEquals("0", PlaceholderValues.number(0, ""));
        assertEquals("999", PlaceholderValues.number(999, ""));
        assertEquals("1.000", PlaceholderValues.number(1000, ""));
        assertEquals("1.234.567", PlaceholderValues.number(1_234_567, ""));
        assertEquals("-12.500", PlaceholderValues.number(-12_500, ""));

        ZoneId z = ZoneId.of("America/Santiago");
        long sunday2330 = ZonedDateTime.of(2026, 10, 25, 23, 30, 0, 0, z).toEpochSecond();
        assertEquals("0d 00h 40m", values(sunday2330).value("week_countdown", null, LEADER, null));
        long mondayAfter = ZonedDateTime.of(2026, 10, 26, 0, 11, 0, 0, z).toEpochSecond();
        assertTrue(values(mondayAfter).value("week_countdown", null, LEADER, null).startsWith("6d 23h 59m"));
        assertEquals("0d 10h 00m", PlaceholderValues.duration(36000));
    }
}
