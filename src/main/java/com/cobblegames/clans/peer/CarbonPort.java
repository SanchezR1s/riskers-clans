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

/** Carbon chat tag insertion (design 5.4). Route chosen by the Phase-0 gates G1/G2. */
public interface CarbonPort {
    enum Route { NONE, A_PLACEHOLDER, B_MINIMESSAGE_API, C_NICKNAME_COMPOSER }
    Route route();
    void start(SnapshotHolder snapshot);
    void stop();
    static CarbonPort unavailable() {
        return new CarbonPort() {
            @Override public Route route() { return Route.NONE; }
            @Override public void start(SnapshotHolder s) { }
            @Override public void stop() { }
        };
    }
}
