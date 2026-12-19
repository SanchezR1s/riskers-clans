package com.cobblegames.clans.compose;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Writes a Carbon nickname. Implementations may call Carbon asynchronously; callers never hold the server thread.
 * <p>
 * Ownership rule (compare-and-set, the only mutating method is {@link #write}): the current nickname C is overwritten (or cleared when the
 * desired value is null) only when C is empty, or C equals one of the strings the composer wrote ({@code writtenMm}), or the plain text of C
 * carries a gym glyph ({@code recognizesPlain}: PUA characters players cannot type). Any other C (accented, staff, another mod) is left alone.
 */
public interface NicknameSink {
    boolean available();

    enum Outcome {
        /** nickname written */ WROTE,
        /** Carbon already had exactly this state (same nickname, or no nickname when none was wanted) */ UNCHANGED,
        /** owned nickname removed */ CLEARED,
        /** the current nickname is not ours: left alone */ NOT_OWNED,
        /** Carbon user not loaded / error / timeout: nothing changed, retry later */ FAILED
    }

    /**
     * @param desiredMm      MiniMessage nickname to set, or null = the player should wear no nickname of ours
     * @param writtenMm      every string the composer wrote for this player (MiniMessage), newest first
     * @param recognizesPlain true when a plain nickname carries a known (current or retired) gym badge
     * The future never completes exceptionally.
     */
    CompletableFuture<Outcome> write(UUID player, String desiredMm, Collection<String> writtenMm, Predicate<String> recognizesPlain);

    /** Best effort: ask Carbon to save this user (a write that raced a logout is otherwise lost). Default no-op. */
    default void persist(UUID player) {}
}
