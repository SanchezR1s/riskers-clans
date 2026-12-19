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

/** Outcome of a service call. Expected failures are values, never exceptions; the command layer maps Err to Spanish text. */
public sealed interface Result<T> permits Result.Ok, Result.Err {
    record Ok<T>(T value) implements Result<T> {}
    record Err<T>(ErrorCode code, String detail) implements Result<T> {}

    static <T> Result<T> ok(T v) { return new Ok<>(v); }
    static <T> Result<T> err(ErrorCode c) { return new Err<>(c, ""); }
    static <T> Result<T> err(ErrorCode c, String detail) { return new Err<>(c, detail == null ? "" : detail); }
    default boolean isOk() { return this instanceof Ok; }
}
