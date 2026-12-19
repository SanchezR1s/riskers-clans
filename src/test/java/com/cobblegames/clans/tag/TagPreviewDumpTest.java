package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tool, not a check: TAG_DUMP=<catalog.json>;<out.json> writes the real render of every catalogue option (owner previews). */
class TagPreviewDumpTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "TAG_DUMP", matches = ".+")
    void dump() throws Exception {
        String[] io = System.getenv("TAG_DUMP").split(";");
        JsonTagCatalog cat = JsonTagCatalog.of(Files.readString(Path.of(io[0]), StandardCharsets.UTF_8));
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        out.put("color", rows(cat, TagPolicy.KIND_COLOR, id -> new TagSpec("CLAN", "", "square", id, "", "")));
        out.put("emoji", rows(cat, TagPolicy.KIND_EMOJI, id -> new TagSpec("CLAN", id, "square", "white", "", "")));
        out.put("borde", rows(cat, TagPolicy.KIND_BRACKET, id -> new TagSpec("CLAN", "", id, "white", "", "")));
        out.put("efecto", rows(cat, TagPolicy.KIND_EFFECT, id -> new TagSpec("CLAN", "", "square", "red", id, "")));
        List<Map<String, Object>> combos = new ArrayList<>();
        for (TagSpec sp : new TagSpec[] {
                new TagSpec("FIRE", "flame", "angle", "inferno", "", ""), new TagSpec("AQUA", "drop", "round", "ocean", "", ""),
                new TagSpec("KING", "crown", "square", "gold_rush", "", ""), new TagSpec("ARCO", "star", "dots", "white", "rainbow", ""),
                new TagSpec("LAVA", "sword", "guil", "red", "fire", ""), new TagSpec("NEVE", "shield", "square", "white", "ice", ""),
                new TagSpec("BOSQ", "leaf", "round", "forest", "", ""), new TagSpec("PIKA", "bolt", "angle", "yellow", "shine", "")}) {
            TagRender r = TagRenderer.render(TagPolicy.normalize(sp), TagPolicy.MAX_TIER, ClanState.ACTIVE, cat);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", "/clan tag texto " + sp.text() + " · emoji " + sp.emoji() + " · borde " + sp.bracket() + " · color " + sp.color()
                    + (sp.effect().isEmpty() ? "" : " · efecto " + sp.effect()));
            m.put("minLevel", 1); m.put("minTier", 0); m.put("rank", "");
            m.put("tab", r.tab());
            m.put("chat", r.chat());
            combos.add(m);
        }
        out.put("combo", combos);
        Files.writeString(Path.of(io[1]), new Gson().toJson(out), StandardCharsets.UTF_8);
    }

    private static List<Map<String, Object>> rows(JsonTagCatalog cat, String kind, java.util.function.Function<String, TagSpec> spec) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (TagCatalog.Item it : cat.all(kind)) {
            TagRender r = TagRenderer.render(TagPolicy.normalize(spec.apply(it.id())), TagPolicy.MAX_TIER, ClanState.ACTIVE, cat);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.id());
            m.put("minLevel", it.minLevel());
            m.put("minTier", it.minTier());
            m.put("rank", TagPolicy.rankLabel(it.minTier()));
            m.put("tab", r.tab());
            m.put("chat", r.chat());
            l.add(m);
        }
        return l;
    }
}
