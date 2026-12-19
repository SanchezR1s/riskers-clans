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

/** Every failure a service can return. messageKey() indexes messages_es.json. */
public enum ErrorCode {
    MAINTENANCE, NODE_READ_ONLY, NO_PERMISSION, NOT_IN_CLAN, ALREADY_IN_CLAN, CLAN_FULL, NAME_TAKEN, TAG_TAKEN,
    INVALID_NAME, INVALID_TAG, BAD_WORD, COOLDOWN, INSUFFICIENT_FUNDS, ECONOMY_UNAVAILABLE, CONFLICT, NOT_FOUND,
    STATE_FORBIDS, LIMIT_REACHED, REQUIREMENT_NOT_MET, LOCKED_TIER, NEEDS_CONFIRMATION, TIMEOUT, INTERNAL;
    public String messageKey() { return "error." + name().toLowerCase(Locale.ROOT); }
}
