package com.cobblegames.clans.mission;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Pure 64-bit dedup keys (0 is reserved for "no dedup") and their 16-byte form stored in clan_event_dedup.key_hash. Keys are order-sensitive on
 * purpose: (winner, loser) is not (loser, winner). Collisions are possible in theory (2^-64 per pair) and only ever DROP a point.
 */
public final class DedupKeys {
    private DedupKeys() {}

    /** SplitMix64 finalizer. */
    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static long fold(long h, long v) { return mix(h ^ mix(v + 0x9E3779B97F4A7C15L)); }

    private static long nz(long h) { return h == 0L ? 1L : h; }

    public static long of(UUID a) {
        return nz(fold(fold(17L, a.getMostSignificantBits()), a.getLeastSignificantBits()));
    }

    public static long of(UUID a, UUID b) {
        long h = fold(fold(19L, a.getMostSignificantBits()), a.getLeastSignificantBits());
        return nz(fold(fold(h, b.getMostSignificantBits()), b.getLeastSignificantBits()));
    }

    public static long of(UUID a, UUID b, UUID c) {
        long h = fold(fold(23L, a.getMostSignificantBits()), a.getLeastSignificantBits());
        h = fold(fold(h, b.getMostSignificantBits()), b.getLeastSignificantBits());
        return nz(fold(fold(h, c.getMostSignificantBits()), c.getLeastSignificantBits()));
    }

    public static long of(UUID a, String s) {
        long h = fold(fold(29L, a.getMostSignificantBits()), a.getLeastSignificantBits());
        for (int i = 0; i < s.length(); i++) h = fold(h, s.charAt(i));
        return nz(h);
    }

    /** 16 bytes for clan_event_dedup.key_hash (BINARY(16)): the key and a second independent mix of it. */
    public static byte[] hash16(long key) {
        return ByteBuffer.allocate(16).putLong(key).putLong(mix(key ^ 0x5851F42D4C957F2DL)).array();
    }
}
