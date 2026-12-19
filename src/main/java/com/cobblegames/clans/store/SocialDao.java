package com.cobblegames.clans.store;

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

/** Invites, join requests, cooldowns, bans and login notices. */
public interface SocialDao {
    boolean putInvite(Tx tx, Invite invite) throws java.sql.SQLException;
    Optional<Invite> invite(Tx tx, long clanId, UUID uuid) throws java.sql.SQLException;
    List<Invite> invitesFor(Tx tx, UUID uuid) throws java.sql.SQLException;
    int deleteInvites(Tx tx, UUID uuid) throws java.sql.SQLException;
    boolean putRequest(Tx tx, JoinRequest r) throws java.sql.SQLException;
    List<JoinRequest> requestsFor(Tx tx, long clanId) throws java.sql.SQLException;
    boolean deleteRequest(Tx tx, long clanId, UUID uuid) throws java.sql.SQLException;
    void putCooldown(Tx tx, Cooldown c) throws java.sql.SQLException;
    Optional<Cooldown> cooldown(Tx tx, UUID uuid, CooldownKind kind, long clanId) throws java.sql.SQLException;
    Optional<ClanBan> ban(Tx tx, UUID uuid, long clanId) throws java.sql.SQLException;
    long addNotice(Tx tx, Notice n) throws java.sql.SQLException;
    List<Notice> unreadNotices(Tx tx, UUID uuid) throws java.sql.SQLException;
    int markNoticesRead(Tx tx, UUID uuid, long now) throws java.sql.SQLException;
    /** Marks only these notice ids (the ones actually shown to the player). */
    int markNoticesReadByIds(Tx tx, UUID uuid, java.util.List<Long> ids, long now) throws java.sql.SQLException;
    /** Housekeeping: expired invites/requests/cooldowns/reservations. */
    int purgeExpired(Tx tx, long now) throws java.sql.SQLException;
}
