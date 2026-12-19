package com.cobblegames.clans.week;

/** The (week, step) lease epoch no longer matches: another node took over. The caller stops immediately and does not mark the step failed. */
public final class LeaseLostException extends RuntimeException {
    public LeaseLostException(int weekId, CloseStep step) {
        super("lease perdido: semana " + weekId + " paso " + step);
    }
}
