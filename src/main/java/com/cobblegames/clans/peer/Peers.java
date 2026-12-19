package com.cobblegames.clans.peer;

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

/** All optional peers. Fields are never null: absent peers are unavailable() no-ops, so callers branch on available() only. */
public record Peers(EconomyPort economy, LuckPermsPort luckPerms, PermissionsPort permissions, CourierPort courier,
                    CobblemonPort cobblemon, CarbonPort carbon, WebhookPort webhook) {
    public static Peers none(PermissionsPort permissions) {
        return new Peers(EconomyPort.unavailable(), LuckPermsPort.unavailable(), permissions, CourierPort.unavailable(),
                CobblemonPort.unavailable(), CarbonPort.unavailable(), WebhookPort.unavailable());
    }
}
