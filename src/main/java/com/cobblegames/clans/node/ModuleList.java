package com.cobblegames.clans.node;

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

/** Initialisation order = dependency order. Add the real module class here; each *Module is the stub entry point of its package. */
public final class ModuleList {
    private ModuleList() {}
    public static List<ClansModule> all() {
        return List.of(
                new com.cobblegames.clans.sync.SyncModule(),
                new com.cobblegames.clans.tag.TagModule(),
                new com.cobblegames.clans.membership.MembershipModule(),
                new com.cobblegames.clans.tax.TaxModule(),
                new com.cobblegames.clans.bank.BankModule(),
                new com.cobblegames.clans.mission.MissionModule(),
                new com.cobblegames.clans.week.WeekModule(),
                new com.cobblegames.clans.xp.XpModule(),
                new com.cobblegames.clans.prize.PrizeModule(),
                new com.cobblegames.clans.display.DisplayModule(),
                new com.cobblegames.clans.chat.ChatModule(),
                new com.cobblegames.clans.claims.SharedClaimsModule(),
                new com.cobblegames.clans.home.HomeModule(),
                new com.cobblegames.clans.shop.ShopModule(),
                new com.cobblegames.clans.command.CommandModule());
    }
}
