package com.cobblegames.clans;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Migration;
import com.cobblegames.clans.db.Migrations;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.node.NodeMode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScaffoldTest {
    @Test
    void sqlSplitterIgnoresCommentsAndQuotedSemicolons() {
        List<String> s = SqlSplitter.split("-- it's a comment; with semicolon\nCREATE TABLE a (x INT);\nINSERT INTO a VALUES ('x;y');\n");
        assertEquals(2, s.size());
        assertTrue(s.get(1).contains("'x;y'"));
    }

    @Test
    void everyMigrationResourceExistsAndIsIdempotent() throws Exception {
        for (Migration m : Migrations.ALL) {
            try (InputStream in = getClass().getResourceAsStream(m.resource())) {
                assertNotNull(in, m.resource());
                String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String stmt : SqlSplitter.split(sql)) {
                    assertTrue(stmt.startsWith("CREATE TABLE IF NOT EXISTS") || stmt.contains("IF NOT EXISTS"),
                            "non-idempotent statement: " + stmt.substring(0, Math.min(60, stmt.length())));
                }
            }
        }
        assertEquals(Migrations.ALL.size(), Migrations.latest());
    }

    @Test
    void settingsDefaultsAreOwnerHalvedValues() {
        ClanSettings s = ClanSettings.defaults();
        assertEquals(50_000, s.createCost());
        assertEquals(2_000, s.taxPerMember());
        assertEquals(10_000 + 2_000 * 10, s.taxBase(1) + s.taxPerMember() * 10);
        assertEquals(25_000, s.levelCost(2));
        assertEquals(400_000, s.levelCost(5));
        assertEquals(30, s.slots(5));
        assertTrue(SettingKeys.defaults().containsKey(SettingKeys.FROZEN_ALL));
    }

    @Test
    void configRoundTripAndRestartOnlyKeys() {
        ClansConfig a = new ClansConfig();
        a.nodeId = "survival";
        a.nodeMode = NodeMode.FULL;
        ClansConfig parsed = ConfigManager.parseString(ConfigManager.GSON.toJson(a));
        assertEquals(NodeMode.FULL, parsed.nodeMode);
        assertEquals(3, parsed.effectivePoolSize());
        assertTrue(parsed.validate().isEmpty());
        parsed.redis.database = 12;
        assertFalse(parsed.validate().isEmpty());
    }

    @Test
    void defaultTierGroupsAreTheOwnerLadderInSurvivalContext() {
        com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(SettingKeys.defaults().get(SettingKeys.TIER_GROUPS)).getAsJsonObject();
        String[] ladder = {"aprendiz", "experto", "elite", "pro", "maestro", "leyenda", "titan"};
        for (String r : ladder) assertEquals(r, o.get(r).getAsString(), r);
        assertEquals("server=survival", o.get("_context").getAsString());
        assertEquals(ladder.length + 1, o.size(), "vip / youtuber / mvp / staff are not listed, so they are ignored");
    }

    @Test
    void poolDefaultsMatchPhase0AndIdleTimeoutIsBelowMaxLifetime() {
        ClansConfig full = new ClansConfig();
        full.nodeMode = NodeMode.FULL;
        assertEquals(3, full.effectivePoolSize());
        ClansConfig display = new ClansConfig();
        display.nodeMode = NodeMode.DISPLAY;
        assertEquals(2, display.effectivePoolSize());
        assertTrue(com.cobblegames.clans.db.MariaDbPool.IDLE_TIMEOUT_MS < com.cobblegames.clans.db.MariaDbPool.MAX_LIFETIME_MS);
    }
}
