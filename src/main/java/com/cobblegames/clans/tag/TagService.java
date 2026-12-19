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

/** Tag editing and previews (design 5.5 editor, driven by commands: Ceremony GUIs call /clan tag ...). */
public interface TagService {
    /** Sanitise, skeleton uniqueness, tier unlock check with the exact reason, 7-day change limit, chargeInTx (first free), auto-approve + review queue. */
    CompletableFuture<Result<TagRender>> setTag(Actor a, TagSpec spec);
    /** No IO: renders from the snapshot for the preview line. */
    Result<TagRender> preview(Actor a, TagSpec spec);
    /** Lock reasons for every catalogue item for this clan, in Spanish ("Requiere nivel 4 de clan y rango Elite del lider"). Snapshot only. */
    List<UnlockInfo> unlocks(long clanId);
    record UnlockInfo(String kind, String id, boolean unlocked, String reasonEs, String name) {
        public UnlockInfo(String kind, String id, boolean unlocked, String reasonEs) { this(kind, id, unlocked, reasonEs, id); }
    }
    /** Catalogue text of one item (C4): field name | lore | category. Empty when the item or the field does not exist. No IO. */
    default String itemText(String kind, String id, String field) { return ""; }
    CompletableFuture<Result<Ack>> adminSetTag(Actor admin, long clanId, TagSpec spec);
    CompletableFuture<List<ClanRow>> reviewQueue();
    CompletableFuture<Result<Ack>> reviewDecision(Actor admin, long clanId, boolean approve);
}
