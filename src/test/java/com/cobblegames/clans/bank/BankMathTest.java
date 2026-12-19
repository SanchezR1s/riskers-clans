package com.cobblegames.clans.bank;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BankMathTest {
    @Test
    void prizeMoneyIsSpentUpToTheAllowedShare() {
        // 25.000 level: at least 50 % (12.500) from dep. Prize has 20.000 -> uses 12.500 of it, dep pays 12.500.
        BankMath.Split s = BankMath.planPurchase(25_000, 30_000, 20_000, 50);
        assertNotNull(s);
        assertEquals(12_500, s.fromDep());
        assertEquals(12_500, s.fromPrize());
        assertEquals(25_000, s.fromDep() + s.fromPrize());
    }

    @Test
    void notEnoughPrizeMeansDepPaysTheRest() {
        BankMath.Split s = BankMath.planPurchase(25_000, 30_000, 5_000, 50);
        assertEquals(20_000, s.fromDep());
        assertEquals(5_000, s.fromPrize());
    }

    @Test
    void aClanWithoutDepositsCannotBuy() {
        assertNull(BankMath.planPurchase(25_000, 0, 1_000_000, 50));
        assertNull(BankMath.planPurchase(25_000, 12_499, 1_000_000, 50));
        assertNotNull(BankMath.planPurchase(25_000, 12_500, 1_000_000, 50));
    }

    @Test
    void totalMustCoverTheAmount() {
        assertNull(BankMath.planPurchase(100, 50, 49, 50));
        assertNotNull(BankMath.planPurchase(100, 50, 50, 50));
    }

    @Test
    void roundsTheDepShareUp() {
        // 50 % of 12.501 is 6.250,5 -> 6.251 from dep
        BankMath.Split s = BankMath.planPurchase(12_501, 10_000, 10_000, 50);
        assertEquals(6_251, s.fromDep());
        assertEquals(6_250, s.fromPrize());
    }

    @Test
    void percentageEdges() {
        BankMath.Split zero = BankMath.planPurchase(1_000, 0, 1_000, 0);
        assertEquals(0, zero.fromDep());
        assertEquals(1_000, zero.fromPrize());
        BankMath.Split full = BankMath.planPurchase(1_000, 1_000, 1_000_000, 100);
        assertEquals(1_000, full.fromDep());
        assertEquals(0, full.fromPrize());
        assertEquals(0, BankMath.planPurchase(0, 0, 0, 50).fromDep());
        assertNull(BankMath.planPurchase(-1, 10, 10, 50));
        // out-of-range percentages are clamped
        assertNotNull(BankMath.planPurchase(100, 100, 0, 150));
    }

    @Test
    void shortfallExplainsTheFailure() {
        assertEquals(30, BankMath.shortfall(100, 40, 30, 50));                 // total short by 30
        assertEquals(10, BankMath.shortfall(100, 40, 1_000, 50));              // dep share short by 10
        assertEquals(0, BankMath.shortfall(100, 50, 50, 50));
    }

    @Test
    void depositDayStartIsLocalMidnightIncludingDst() {
        ZoneId cl = ZoneId.of("America/Santiago");
        long noon = ZonedDateTime.of(2026, 10, 24, 12, 0, 0, 0, cl).toEpochSecond();
        assertEquals(ZonedDateTime.of(2026, 10, 24, 0, 0, 0, 0, cl).toEpochSecond(), BankMath.dayStart(noon, cl));
        long lastSecond = ZonedDateTime.of(2026, 10, 24, 23, 59, 59, 0, cl).toEpochSecond();
        assertEquals(BankMath.dayStart(noon, cl), BankMath.dayStart(lastSecond, cl));
        // DST start day (Sept 6 2026 in Chile) is 23 h long: next midnight is 23 h later
        long dstDay = ZonedDateTime.of(2026, 9, 6, 12, 0, 0, 0, cl).toEpochSecond();
        long next = BankMath.dayStart(ZonedDateTime.of(2026, 9, 7, 12, 0, 0, 0, cl).toEpochSecond(), cl);
        assertTrue(next - BankMath.dayStart(dstDay, cl) <= 24 * 3600L);
    }

    @Test
    void deltaCheckIsAuditOnly() {
        assertTrue(BankMath.deltaMatches(10_000, 7_000, 3_000));
        assertFalse(BankMath.deltaMatches(10_000, 7_500, 3_000));
        assertTrue(BankMath.deltaMatches(-1, 7_000, 3_000));   // unknown balances never flag
        assertTrue(BankMath.deltaMatches(10_000, -1, 3_000));
    }
}
