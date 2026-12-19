package com.cobblegames.clans.shop;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** ShopCatalog (SkiesGUIs menu parsing + reload) and ShopRules. Pure: no DB, no Minecraft. */
class ShopPureTest {

    /** Same shape as the live tienda_bloques_*.json files (four clicks: 1, 8, 64 and 16 units). */
    private static String menu(String key, String item, String name, long unit) {
        StringBuilder sb = new StringBuilder("{\"title\":\"x\",\"size\":6,\"items\":{");
        sb.append("\"saldo\":{\"item\":\"minecraft:gold_ingot\",\"slots\":[4],\"name\":\"<gold>Tu Saldo\"},");
        sb.append("\"volver\":{\"item\":\"minecraft:paper\",\"click_actions\":{\"back\":{\"type\":\"OPEN_GUI\",\"click\":\"ANY\",\"id\":\"tienda_bloques\"}}},");
        sb.append("\"").append(key).append("\":{\"item\":\"").append(item).append("\",\"name\":\"").append(name).append("\",\"click_actions\":{");
        String[] clicks = {"left_click", "right_click", "shift_left_click", "shift_right_click"};
        int[] counts = {1, 8, 64, 16};
        for (int i = 0; i < 4; i++) {
            if (i > 0) sb.append(',');
            sb.append("\"entregar_q").append(i).append("\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"").append(clicks[i])
                    .append("\",\"commands\":[\"give %player% ").append(item).append(' ').append(counts[i]).append("\"]},");
            sb.append("\"aviso_q").append(i).append("\":{\"type\":\"MESSAGE\",\"click\":\"").append(clicks[i]).append("\",\"message\":[\"ok\"]},");
            sb.append("\"cobrar_q").append(i).append("\":{\"type\":\"CURRENCY_WITHDRAW\",\"click\":\"").append(clicks[i])
                    .append("\",\"economy\":\"IMPACTOR\",\"currency\":\"impactor:dollars\",\"amount\":").append(unit * counts[i]).append('}');
        }
        sb.append("}}}}");
        return sb.toString();
    }

    @Test
    void parsesUnitPriceAndPlainNameFromAShopMenu() {
        Map<String, ShopCatalog.Entry> out = new LinkedHashMap<>();
        ShopCatalog.parseInto(menu("cobblestone", "minecraft:cobblestone", "<white><bold>Adoquín", 16), out);
        assertEquals(1, out.size(), "saldo and volver are not shop entries");
        ShopCatalog.Entry e = out.get("minecraft:cobblestone");
        assertEquals(16, e.unitPrice());
        assertEquals("Adoquín", e.name());
    }

    @Test
    void aBulkDiscountNeverLowersTheClanPriceAndAFreeGiveIsIgnored() {
        String json = "{\"items\":{"
                + "\"a\":{\"item\":\"minecraft:glass\",\"name\":\"Vidrio\",\"click_actions\":{"
                + "\"g1\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"left_click\",\"commands\":[\"give %player% minecraft:glass 1\"]},"
                + "\"c1\":{\"type\":\"CURRENCY_WITHDRAW\",\"click\":\"left_click\",\"amount\":40},"
                + "\"g2\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"right_click\",\"commands\":[\"give %player% minecraft:glass 64\"]},"
                + "\"c2\":{\"type\":\"CURRENCY_WITHDRAW\",\"click\":\"right_click\",\"amount\":2000}}},"
                + "\"regalo\":{\"item\":\"minecraft:dirt\",\"click_actions\":{"
                + "\"g\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"left_click\",\"commands\":[\"give %player% minecraft:dirt 64\"]}}},"
                + "\"otro\":{\"item\":\"minecraft:stone\",\"click_actions\":{"
                + "\"g\":{\"type\":\"COMMAND_CONSOLE\",\"click\":\"left_click\",\"commands\":[\"say hola\"]},"
                + "\"c\":{\"type\":\"CURRENCY_WITHDRAW\",\"click\":\"left_click\",\"amount\":5}}}}}";
        Map<String, ShopCatalog.Entry> out = new LinkedHashMap<>();
        ShopCatalog.parseInto(json, out);
        assertEquals(1, out.size());
        assertEquals(40, out.get("minecraft:glass").unitPrice(), "2000/64 = 31.25 is the bulk price; the clan pays the single-unit price");
    }

    @Test
    void reloadReadsOnlyPrefixedFilesKeepsTheLastGoodCatalogueAndSeesEdits(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("tienda_bloques_piedra.json"), menu("stone", "minecraft:stone", "Piedra", 20), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("tienda_bloques_vidrio.json"), menu("glass", "minecraft:glass", "Vidrio", 40), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("tienda_gemas.json"), menu("key", "minecraft:tripwire_hook", "Llave", 9000), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("tienda_bloques_piedra.json.bak-x"), menu("tnt", "minecraft:tnt", "TNT", 1), StandardCharsets.UTF_8);
        ShopCatalog cat = new ShopCatalog();
        assertTrue(cat.reload(dir, "tienda_bloques_"));
        assertEquals(2, cat.entries().size(), "gem shop and .bak files are never read");
        assertEquals(20, cat.find("stone").unitPrice(), "plain id = minecraft namespace");
        assertEquals(40, cat.find("MINECRAFT:GLASS").unitPrice());
        assertNull(cat.find("minecraft:tripwire_hook"));
        assertFalse(cat.reload(dir, "tienda_bloques_"), "nothing changed = nothing re-read");

        Path stone = dir.resolve("tienda_bloques_piedra.json");
        Files.writeString(stone, "{ not json", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(stone, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        assertFalse(cat.reload(dir, "tienda_bloques_"));
        assertEquals(20, cat.find("stone").unitPrice(), "a broken file keeps the last good catalogue");

        Files.writeString(stone, menu("stone", "minecraft:stone", "Piedra", 25), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(stone, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 10_000));
        assertTrue(cat.reload(dir, "tienda_bloques_"));
        assertEquals(25, cat.find("stone").unitPrice(), "a repriced server shop reprices the clan shop");

        assertTrue(cat.reload(dir.resolve("missing"), "tienda_bloques_"));
        assertTrue(cat.entries().isEmpty(), "no SkiesGUIs folder = empty shop, never a crash");
    }

    @Test
    void rulesRoleCostAndLimits() {
        ClanSettings def = ClanSettings.defaults();
        assertFalse(ShopRules.enabled(def), "ships switched off");
        assertTrue(ShopRules.canBuy(def, ClanRole.LEADER));
        assertTrue(ShopRules.canBuy(def, ClanRole.OFFICER), "owner 11-14: leaders and officers");
        assertFalse(ShopRules.canBuy(def, ClanRole.MEMBER));
        assertFalse(ShopRules.canBuy(def, null));
        ClanSettings leaderOnly = new ClanSettings(Map.of("shopRole", "1"));
        assertFalse(ShopRules.canBuy(leaderOnly, ClanRole.OFFICER));
        assertFalse(ShopRules.canBuy(new ClanSettings(Map.of("shopRole", "9")), ClanRole.MEMBER), "a bad value never lets plain members buy");

        assertEquals(1024, ShopRules.cost(def, 16, 64));
        assertEquals(1536, ShopRules.cost(new ClanSettings(Map.of("shopPricePct", "150")), 16, 64));
        assertEquals(512, ShopRules.cost(new ClanSettings(Map.of("shopPricePct", "1")), 16, 64), "the multiplier is clamped at 50 %");
        assertEquals(9, ShopRules.cost(new ClanSettings(Map.of("shopPricePct", "50")), 17, 1), "rounded up");
        assertEquals(2304, ShopRules.maxUnits(def));
        assertFalse(ShopRules.announces(def, 1999), "a one-block click does not flood the clan chat");
        assertTrue(ShopRules.announces(def, 2000));
        assertFalse(ShopRules.announces(new ClanSettings(Map.of("shopAnnounce", "false")), 999_999));
        assertEquals(400_000, ShopRules.clanWeeklyMax(def));
        assertEquals(2304, ShopRules.maxUnits(new ClanSettings(Map.of("shopMaxUnits", "999999"))));
        assertEquals(250_000, ShopRules.officerDailyMax(def));
        assertEquals("tienda_bloques_", ShopRules.sourcePrefix(def));
        assertEquals("tienda_bloques_", ShopRules.sourcePrefix(new ClanSettings(Map.of("shopSourcePrefix", "../secreto_"))), "never a path");
        assertEquals("deco_", ShopRules.sourcePrefix(new ClanSettings(Map.of("shopSourcePrefix", "deco_"))));
    }

    @Test
    void inventoryCapacityCountsEmptySlotsAndRoomInStacksOfTheSameItemOnly() {
        int[] empty = new int[36];
        assertEquals(2304, ShopRules.capacity(64, empty), "36 empty slots of a 64-stack item");
        assertEquals(576, ShopRules.capacity(16, empty), "36 empty slots of a 16-stack item");
        int[] full = new int[36];
        java.util.Arrays.fill(full, -1);
        assertEquals(0, ShopRules.capacity(64, full), "an inventory full of other items takes nothing");
        full[0] = 64;
        assertEquals(0, ShopRules.capacity(64, full), "a full stack of the same item has no room");
        full[0] = 10;
        full[1] = 0;
        assertEquals(54 + 64, ShopRules.capacity(64, full), "room in a partial stack + one empty slot");
        full[2] = 99;
        assertEquals(54 + 64, ShopRules.capacity(64, full), "an over-stacked slot never counts as negative room");
        assertEquals(0, ShopRules.capacity(0, empty));
        assertEquals(0, ShopRules.capacity(64, null));
    }
}
