package com.example.cracker;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

public final class DeepslateSeedFinisher {
    private static final int MAX_SAMPLES = 2048;
    private static final int MAX_PER_CHUNK = 24;
    private static final long GOLDEN_RATIO_64 = -7046029254386353131L;
    private static final long SILVER_RATIO_64 = 7640891576956012809L;
    private static final long DEEPSLATE_HASH_LO;
    private static final long DEEPSLATE_HASH_HI;

    static {
        // md5 big endian 128 bit hash of minecraft deepslate matching positional random factory from hash of
        try {
            final byte[] digest = MessageDigest.getInstance("MD5")
                    .digest("minecraft:deepslate".getBytes(StandardCharsets.UTF_8));
            final ByteBuffer buffer = ByteBuffer.wrap(digest);
            DEEPSLATE_HASH_LO = buffer.getLong();
            DEEPSLATE_HASH_HI = buffer.getLong();
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record DeepslateObs(int x, int y, int z, long posSeed, int threshold24, boolean isDeepslate) {}

    public record DeepslateFinishResult(
            OptionalLong seed64,
            int bestHits,
            int secondBestHits,
            int samplesUsed,
            long elapsedMs
    ) {}

    private DeepslateSeedFinisher() {}

    public static List<DeepslateObs> collectObservations(final Level level, final ChunkPos center, final int radius) {
        // bucket by y so we can interleave all thresholds 1/8 through 7/8 near the front for fast pruning
        @SuppressWarnings("unchecked")
        final List<DeepslateObs>[] bucketsByY = new List[8];
        for (int y = 1; y <= 7; y++) {
            bucketsByY[y] = new ArrayList<>(350);
        }

        int totalCollected = 0;
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dcx = -radius; dcx <= radius && totalCollected < MAX_SAMPLES + 512; dcx++) {
            for (int dcz = -radius; dcz <= radius && totalCollected < MAX_SAMPLES + 512; dcz++) {
                final int chunkX = VersionCompat.chunkX(center) + dcx;
                final int chunkZ = VersionCompat.chunkZ(center) + dcz;
                final LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }

                int chunkCount = 0;

                // stay inside local x and z 1 to 14 so all six neighbors live in this chunk avoiding edge anti xray
                for (int worldY = 1; worldY <= 7 && chunkCount < MAX_PER_CHUNK; worldY++) {
                    if (bucketsByY[worldY].size() >= 420) {
                        continue;
                    }

                    // deepslate spawns when next float < (8 - y) / 8 which equals top 24 bits < (8 - y) << 21
                    final int threshold24 = (8 - worldY) << 21;
                    int perYInChunk = 0;

                    for (int localX = 1; localX <= 14 && perYInChunk < 8 && chunkCount < MAX_PER_CHUNK; localX++) {
                        final int worldX = (chunkX << 4) + localX;

                        for (int localZ = 1; localZ <= 14 && perYInChunk < 8 && chunkCount < MAX_PER_CHUNK; localZ++) {
                            final int worldZ = (chunkZ << 4) + localZ;
                            final BlockState state = chunk.getBlockState(cursor.set(worldX, worldY, worldZ));
                            final boolean isDeepslate = state.is(Blocks.DEEPSLATE);
                            if (!isDeepslate && !state.is(Blocks.STONE)) {
                                continue;
                            }

                            // require direct air exposure and zero fluid contact to avoid anti xray lava obscures and cobblestone water mixes
                            final BlockState east = chunk.getBlockState(cursor.set(worldX + 1, worldY, worldZ));
                            final BlockState west = chunk.getBlockState(cursor.set(worldX - 1, worldY, worldZ));
                            final BlockState above = chunk.getBlockState(cursor.set(worldX, worldY + 1, worldZ));
                            final BlockState below = chunk.getBlockState(cursor.set(worldX, worldY - 1, worldZ));
                            final BlockState south = chunk.getBlockState(cursor.set(worldX, worldY, worldZ + 1));
                            final BlockState north = chunk.getBlockState(cursor.set(worldX, worldY, worldZ - 1));

                            final boolean exposedToAir = east.isAir() || west.isAir() || above.isAir()
                                    || below.isAir() || south.isAir() || north.isAir();
                            if (!exposedToAir) {
                                continue;
                            }

                            final boolean touchesFluid = !east.getFluidState().isEmpty() || !west.getFluidState().isEmpty()
                                    || !above.getFluidState().isEmpty() || !below.getFluidState().isEmpty()
                                    || !south.getFluidState().isEmpty() || !north.getFluidState().isEmpty();
                            if (touchesFluid) {
                                continue;
                            }

                            bucketsByY[worldY].add(new DeepslateObs(
                                    worldX, worldY, worldZ, Mth.getSeed(worldX, worldY, worldZ), threshold24, isDeepslate));
                            perYInChunk++;
                            chunkCount++;
                            totalCollected++;
                        }
                    }
                }
            }
        }

        // interleave y levels round robin so early samples probe all top 3 bits of next float right away
        final int[] yOrder = {4, 3, 5, 2, 6, 1, 7};
        final int[] bucketIdx = new int[8];
        final List<DeepslateObs> combined = new ArrayList<>(Math.min(MAX_SAMPLES, totalCollected));

        boolean progressed = true;
        while (combined.size() < MAX_SAMPLES && progressed) {
            progressed = false;

            for (final int y : yOrder) {
                if (bucketIdx[y] < bucketsByY[y].size()) {
                    combined.add(bucketsByY[y].get(bucketIdx[y]++));
                    progressed = true;
                    if (combined.size() >= MAX_SAMPLES) {
                        break;
                    }
                }
            }
        }

        return combined;
    }

    public static DeepslateFinishResult finish64(final long worldSeed48, final List<DeepslateObs> allObs) {
        final long startNs = System.nanoTime();
        final int sampleCount = Math.min(allObs.size(), MAX_SAMPLES);

        if (sampleCount < 128) {
            return new DeepslateFinishResult(OptionalLong.empty(), 0, 0, sampleCount, (System.nanoTime() - startNs) / 1_000_000L);
        }

        final long[] posSeeds = new long[sampleCount];
        final int[] thresholds = new int[sampleCount];
        final boolean[] expectedDeepslate = new boolean[sampleCount];

        for (int i = 0; i < sampleCount; i++) {
            final DeepslateObs obs = allObs.get(i);
            posSeeds[i] = obs.posSeed();
            thresholds[i] = obs.threshold24();
            expectedDeepslate[i] = obs.isDeepslate();
        }

        final long base48 = worldSeed48 & LargeFeatureSeedInverter.MASK48;
        int bestHits = -1;
        int secondHits = -1;
        long bestSeed = 0L;

        // sweep all 65536 upper 16 bit sister seeds
        for (int upper16 = 0; upper16 < 65536; upper16++) {
            final long cand64 = (((long) upper16) << 48) | base48;

            // step 1 upgrade seed to 128 bit then fork positional for the world random state
            final long unmixedLo = cand64 ^ 0x6A09E667F3BCC909L;
            long state0 = mixStafford13(unmixedLo);
            long state1 = mixStafford13(unmixedLo + GOLDEN_RATIO_64);
            if ((state0 | state1) == 0L) {
                state0 = GOLDEN_RATIO_64;
                state1 = SILVER_RATIO_64;
            }

            final long rootLo = Long.rotateLeft(state0 + state1, 17) + state0;
            final long xorTemp = state1 ^ state0;
            state0 = Long.rotateLeft(state0, 49) ^ xorTemp ^ (xorTemp << 21);
            state1 = Long.rotateLeft(xorTemp, 28);
            final long rootHi = Long.rotateLeft(state0 + state1, 17) + state0;

            // step 2 xor with md5 hash of minecraft deepslate then fork positional again
            long ds0 = DEEPSLATE_HASH_LO ^ rootLo;
            long ds1 = DEEPSLATE_HASH_HI ^ rootHi;
            if ((ds0 | ds1) == 0L) {
                ds0 = GOLDEN_RATIO_64;
                ds1 = SILVER_RATIO_64;
            }

            final long factoryLo = Long.rotateLeft(ds0 + ds1, 17) + ds0;
            final long dsTemp = ds1 ^ ds0;
            ds0 = Long.rotateLeft(ds0, 49) ^ dsTemp ^ (dsTemp << 21);
            ds1 = Long.rotateLeft(dsTemp, 28);
            final long factoryHi = Long.rotateLeft(ds0 + ds1, 17) + ds0;

            // step 3 evaluate at(x y z) which xors mth get seed into factory lo with no remix
            // lossless early exit once misses already drop below second hits
            int hits = 0;
            final int maxMisses = (secondHits >= 0) ? (sampleCount - secondHits - 1) : sampleCount;
            int misses = 0;

            for (int i = 0; i < sampleCount; i++) {
                long block0 = posSeeds[i] ^ factoryLo;
                long block1 = factoryHi;
                if ((block0 | block1) == 0L) {
                    block0 = GOLDEN_RATIO_64;
                    block1 = SILVER_RATIO_64;
                }

                final long raw = Long.rotateLeft(block0 + block1, 17) + block0;
                final boolean predictedDeepslate = ((int) (raw >>> 40)) < thresholds[i];

                if (predictedDeepslate == expectedDeepslate[i]) {
                    hits++;
                } else if (++misses > maxMisses) {
                    hits = -1;
                    break;
                }
            }

            if (hits > bestHits) {
                secondHits = bestHits;
                bestHits = hits;
                bestSeed = cand64;
            } else if (hits > secondHits) {
                secondHits = hits;
            }
        }

        final long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        final int bestMisses = sampleCount - bestHits;
        final int minHits = (int) Math.ceil(sampleCount * 0.96);

        // nearest wrong sister seed can collide on top bits and agree on roughly 98 percent of blocks
        // scaling margin with sqrt of misses tolerates rare non gradient stone while still separating collisions
        final int minMargin = Math.max(5, (int) Math.ceil(Math.sqrt(bestMisses) * 2.0));
        final boolean confident = bestHits >= minHits && (bestHits - secondHits) >= minMargin;

        return new DeepslateFinishResult(
                confident ? OptionalLong.of(bestSeed) : OptionalLong.empty(),
                bestHits, secondHits, sampleCount, elapsedMs);
    }

    // stafford variant 13 splitmix64 finalizer
    private static long mixStafford13(long z) {
        z = (z ^ (z >>> 30)) * -4658895280553007687L;
        z = (z ^ (z >>> 27)) * -7723592293110705685L;
        return z ^ (z >>> 31);
    }
}
