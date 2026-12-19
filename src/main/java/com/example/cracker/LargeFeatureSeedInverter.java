package com.example.cracker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class LargeFeatureSeedInverter {
    public static final long A = 25214903917L;
    public static final long C = 11L;
    public static final long MASK48 = (1L << 48) - 1L;

    // 2 step and 4 step lcg constants mod 2^48 since nextLong pulls 32 bits from steps 2 and 4
    private static final long A2 = (A * A) & MASK48;
    private static final long C2 = (A * C + C) & MASK48;
    private static final long A4 = (A2 * A2) & MASK48;
    private static final long C4 = (A2 * C2 + C2) & MASK48;

    private LargeFeatureSeedInverter() {}

    // forward evaluation of set large feature seed returning the unscrambled 48 bit chunk seed
    public static long forward(final long worldSeed, final int chunkX, final int chunkZ) {
        long state = (worldSeed ^ A) & MASK48;

        state = (state * A + C) & MASK48;
        final int xHi = (int) (state >>> 16);
        state = (state * A + C) & MASK48;
        final int xLo = (int) (state >>> 16);
        final long xScale = ((long) xHi << 32) + (long) xLo;

        state = (state * A + C) & MASK48;
        final int zHi = (int) (state >>> 16);
        state = (state * A + C) & MASK48;
        final int zLo = (int) (state >>> 16);
        final long zScale = ((long) zHi << 32) + (long) zLo;

        return (((long) chunkX * xScale) ^ ((long) chunkZ * zScale) ^ worldSeed) & MASK48;
    }

    // invert (cx * xscale ^ cz * zscale ^ worldseed) mod 2^48 via low 16 bit split and 32 bit lifting
    public static List<Long> invert(final long chunkSeed48, final int chunkX, final int chunkZ) {
        final long target = chunkSeed48 & MASK48;
        final List<Long> results = new ArrayList<>(4);

        if (chunkX == 0 && chunkZ == 0) {
            results.add(target);
            return results;
        }

        final int target32 = (int) target;
        final int mult2Low32 = (int) A2;
        final int mult4Low32 = (int) A4;
        final int lcgMultLow32 = (int) A;

        // if cx and cz share t trailing zero bits then the low t bits of cx*xlo ^ cz*zlo are zero
        // so the low t bits of (low16 ^ a) must equal target directly
        final int sharedZeros = Integer.numberOfTrailingZeros(chunkX | chunkZ);
        final int lowMask = (sharedZeros >= 16) ? 0xFFFF : ((1 << sharedZeros) - 1);
        final int requiredLow = (target32 ^ lcgMultLow32) & lowMask;

        int[] activeHigh = new int[64];
        int[] nextHigh = new int[64];

        // split internal state s0 = (high32 << 16) | low16
        // for fixed low16 the low 32 bits of xscale and zscale are linear in high32 mod 2^32
        // xlo = a2 * high32 + ((a2 * low16 + c2) >>> 16) mod 2^32
        // zlo = a4 * high32 + ((a4 * low16 + c4) >>> 16) mod 2^32
        for (int low16 = 0; low16 < 65536; low16++) {
            if ((low16 & lowMask) != requiredLow) {
                continue;
            }

            final int offsetX = (int) (((A2 * low16 + C2) & MASK48) >>> 16);
            final int offsetZ = (int) (((A4 * low16 + C4) & MASK48) >>> 16);
            final int seedLow16 = (low16 ^ lcgMultLow32) & 0xFFFF;

            activeHigh[0] = 0;
            int activeCount = 1;

            // lift high32 one bit at a time from bit 0 to bit 31 since addition multiplication and xor only propagate upward
            for (int bit = 0; bit < 32 && activeCount > 0; bit++) {
                final int bitMask = (bit == 31) ? -1 : ((1 << (bit + 1)) - 1);
                final int wantBits = target32 & bitMask;
                final int bitFlag = 1 << bit;
                int nextCount = 0;

                for (int i = 0; i < activeCount; i++) {
                    final int cand0 = activeHigh[i];
                    final int xLo0 = mult2Low32 * cand0 + offsetX;
                    final int zLo0 = mult4Low32 * cand0 + offsetZ;
                    final int seedLo0 = ((cand0 << 16) ^ lcgMultLow32) & 0xFFFF0000 | seedLow16;

                    if (((chunkX * xLo0 ^ chunkZ * zLo0 ^ seedLo0) & bitMask) == wantBits) {
                        if (nextCount == nextHigh.length) {
                            nextHigh = Arrays.copyOf(nextHigh, nextHigh.length * 2);
                        }
                        nextHigh[nextCount++] = cand0;
                    }

                    final int cand1 = cand0 | bitFlag;
                    final int xLo1 = mult2Low32 * cand1 + offsetX;
                    final int zLo1 = mult4Low32 * cand1 + offsetZ;
                    final int seedLo1 = ((cand1 << 16) ^ lcgMultLow32) & 0xFFFF0000 | seedLow16;

                    if (((chunkX * xLo1 ^ chunkZ * zLo1 ^ seedLo1) & bitMask) == wantBits) {
                        if (nextCount == nextHigh.length) {
                            nextHigh = Arrays.copyOf(nextHigh, nextHigh.length * 2);
                        }
                        nextHigh[nextCount++] = cand1;
                    }
                }

                final int[] swap = activeHigh;
                activeHigh = nextHigh;
                nextHigh = swap;
                activeCount = nextCount;
            }

            // verify the full 48 bits including the upper 16 bits of chunk seed
            for (int i = 0; i < activeCount; i++) {
                final long internalSeed = (Integer.toUnsignedLong(activeHigh[i]) << 16) | low16;
                final long candidateSeed = (internalSeed ^ A) & MASK48;
                if (forward(candidateSeed, chunkX, chunkZ) == target) {
                    results.add(candidateSeed);
                }
            }
        }

        return results;
    }
}
