package com.cobblegames.clans.mission;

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

/** mission_pool.json (ReloadParticipant): base targets, points per event, caps per minute/hour/day, which types are launch-enabled. */
public interface MissionPool extends ReloadParticipant {
    /**
     * label / description: player texts (empty = default name / none). speciality: null = the built-in rule (not GRAN_META, not SALVAJES, not optional).
     * shinyWeight / legendaryWeight (CAPTURADORES), challengePtc / defensePtc (LIDERES), pairPerDay / pairPerWeek (DUELISTAS): C6 knobs, defaults = the old constants.
     */
    record Def(MissionType type, long baseTarget, int pointsPerEvent, int perMinuteCap, int perHourCap, int perPersonWeekCap, boolean launchEnabled, boolean alwaysDoable,
               String label, String description, Boolean speciality, int shinyWeight, int legendaryWeight, int challengePtc, int defensePtc, int pairPerDay, int pairPerWeek) {
        public Def(MissionType type, long baseTarget, int pointsPerEvent, int perMinuteCap, int perHourCap, int perPersonWeekCap, boolean launchEnabled, boolean alwaysDoable) {
            this(type, baseTarget, pointsPerEvent, perMinuteCap, perHourCap, perPersonWeekCap, launchEnabled, alwaysDoable, "", "", null, 20, 10, 25, 10, 2, 3);
        }

        /** Built-in rule unless the file overrides it. */
        public boolean isSpeciality() {
            if (speciality != null) return speciality;
            return type != MissionType.GRAN_META && type != MissionType.SALVAJES && !type.optional;
        }
    }

    /** Generator knobs (mission_pool.json "generator"); the defaults are the old constants. Applied to the NEXT generation only. */
    record Generator(int specialities, int bonusMissions, int activeWindowDays, int minActive, int maxActive, double scaleDivisor, double scaleExponent) {
        public static final Generator DEFAULT = new Generator(3, 1, 14, 5, 20, 10.0, 0.8);
        public long activeWindowSeconds() { return activeWindowDays * 86_400L; }
    }

    Optional<Def> def(MissionType t);
    List<Def> enabled();
    default Generator generator() { return Generator.DEFAULT; }
}
