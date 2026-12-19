package com.cobblegames.clans.mission;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TokenBucketsPairTest {
    @Test
    void winTradingSharesOneCap() {
        TokenBuckets b = new TokenBuckets();
        UUID a = UUID.randomUUID(), c = UUID.randomUUID();
        assertTrue(b.tryPair(a, c, 20261026, 1, 2, 3));
        assertTrue(b.tryPair(c, a, 20261026, 1, 2, 3));
        assertFalse(b.tryPair(a, c, 20261026, 1, 2, 3));   // third win of the pair on the same day, in either direction
    }
}
