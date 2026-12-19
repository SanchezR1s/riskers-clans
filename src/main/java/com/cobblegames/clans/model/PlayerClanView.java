package com.cobblegames.clans.model;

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

/** uuid to membership, published in the snapshot. tag is copied from the clan so tab/nametag lookups are one map hit. */
public record PlayerClanView(UUID uuid, long clanId, ClanRole role, TagRender tag, long clanVersion, long joinedAt) {
    /** Compact form without joinedAt (older snapshot files, tests). */
    public PlayerClanView(UUID uuid, long clanId, ClanRole role, TagRender tag, long clanVersion) {
        this(uuid, clanId, role, tag, clanVersion, 0L);
    }
}
