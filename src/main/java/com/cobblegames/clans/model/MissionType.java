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

/** Launch pool (design 6.3). Optional types are bonus only: they never count for the all-missions bonus nor the streak. */
public enum MissionType {
    GRAN_META(false), CAPTURADORES(false), ENTRENADORES(false), SALVAJES(false), CRIADORES(false), EVOLUCIONADORES(false),
    EXPLORADORES(true), DUELISTAS(false), LIDERES(false), MAZMORRAS(true), INCURSIONES(true), RECOLECTORES(true);
    public final boolean optional;
    MissionType(boolean optional) { this.optional = optional; }
}
