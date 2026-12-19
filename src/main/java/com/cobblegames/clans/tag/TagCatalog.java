package com.cobblegames.clans.tag;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import com.cobblegames.clans.model.*;
import com.cobblegames.clans.db.*;
import com.cobblegames.clans.config.*;
import com.cobblegames.clans.store.*;
import com.cobblegames.clans.sync.*;
import com.cobblegames.clans.node.*;
import com.cobblegames.clans.peer.*;
import com.cobblegames.clans.util.*;
import java.util.concurrent.atomic.*;
import com.cobblegames.clans.mission.*;
import com.cobblegames.clans.tag.*;
import com.cobblegames.clans.membership.*;
import com.cobblegames.clans.tax.*;
import com.cobblegames.clans.bank.*;
import com.cobblegames.clans.week.*;
import com.cobblegames.clans.prize.*;
import com.cobblegames.clans.display.*;
import com.cobblegames.clans.command.*;
import com.cobblegames.clans.admin.*;

/**
 * Immutable catalogue loaded from tag_catalog.json (ReloadParticipant, hot): colours, brackets, emojis (PUA E600-E67F via backslash-u escapes),
 * effects and, for each item, minLevel and minLeaderRank. Both must hold (design 5.3, 7.2).
 */
public interface TagCatalog extends ReloadParticipant {
    /** name / lore / category are optional catalogue texts (C4); name falls back to the id. */
    record Item(String id, String kind, int minLevel, int minTier, String display, String name, String lore, String category) {
        public Item(String id, String kind, int minLevel, int minTier, String display) { this(id, kind, minLevel, minTier, display, "", "", ""); }
        /** Name shown to players: the catalogue name or the id. */
        public String displayName() { return name == null || name.isEmpty() ? id : name; }
        Item withMeta(String n, String l, String c) { return new Item(id, kind, minLevel, minTier, display, n, l, c); }
    }
    /** Look knobs of the catalogue (render block, effect stops, ladder); defaults when the file has none. */
    default TagLook look() { return TagLook.DEFAULT; }
    Optional<Item> find(String kind, String id);
    /** Owner aliases from the optional "aliases" block ({"color": {"rojo": "red"}}), keyed by editor field; empty when absent. */
    default Map<String, String> aliases(String field) { return Map.of(); }
    List<Item> all(String kind);
    /** Tier requirement per kind/id pair is evaluated by TagService with the clan's level and leader tier. */
    int tierOfRank(String rankGroup);
}
