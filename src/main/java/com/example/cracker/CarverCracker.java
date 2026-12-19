package com.example.cracker;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class CarverCracker {
    private static final long LCG_MULT = LargeFeatureSeedInverter.A;
    private static final long LCG_ADD = LargeFeatureSeedInverter.C;
    private static final long MASK48 = LargeFeatureSeedInverter.MASK48;
    // modular inverse of lcg mult mod 2^48 for stepping the lcg backward
    private static final long LCG_MULT_INV = 246154705703781L;
    private static final double ROOM_SIN = Mth.sin(1.5707964f);
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final long PASS_A_MAX_NODES = 16_000_000L;
    private static final long PASS_B_MAX_NODES = 32_000_000L;
    private static final long MAX_WALL_MS = 18_000L;

    public record CrackResult(
            long worldSeed48,
            OptionalLong worldSeed64,
            RoomScanner.FittedRoom sourceRoom,
            int carverIndex,
            double crossChunkScore,
            int crossChunkVoxels,
            long elapsedMs
    ) {}

    // negative carver index means local room state solve covering any cave 0 to 13 and both carver indices
    private record SolveJob(
            RoomScanner.FittedRoom room,
            int carverIndex,
            String mode,
            FastLcgSolver.Constraint[] constraints,
            double estExp
    ) {}

    private CarverCracker() {}

    public static CrackResult crack(final RoomScanner.OpenGrid grid, final ChunkPos center, final int radius,
                                    final List<RoomScanner.FittedRoom> rooms, final OptionalLong hashedSeed,
                                    final Consumer<String> log) {
        return crack(grid, center, radius, rooms, hashedSeed, () -> false, log);
    }

    public static CrackResult crack(final RoomScanner.OpenGrid grid, final ChunkPos center, final int radius,
                                    final List<RoomScanner.FittedRoom> rooms, final OptionalLong hashedSeed,
                                    final BooleanSupplier externalCancel, final Consumer<String> log) {
        final long startNs = System.nanoTime();
        final int roomLimit = Math.min(rooms.size(), 14);

        final List<SolveJob> passA = new ArrayList<>();
        final List<SolveJob> passB = new ArrayList<>();

        for (int roomIdx = 0; roomIdx < roomLimit; roomIdx++) {
            final RoomScanner.FittedRoom room = rooms.get(roomIdx);
            final List<RoomScanner.TunnelPortal> portals = room.portals();
            final int portalCount = Math.min(portals.size(), room.score() >= 0.86 ? 4 : 2);
            final boolean allowPassB = room.score() >= 0.85;

            // cave 0 jobs include is start chunk at step 1 for extra entropy and zero backward walk
            for (int carverIdx = 0; carverIdx <= 1; carverIdx++) {
                if (carverIdx == 1 && room.y() > 47) {
                    continue;
                }

                for (int a = 0; a < portalCount; a++) {
                    for (int b = 0; b < portalCount; b++) {
                        if (a == b && portals.get(a).voxelCount() < 35) {
                            continue;
                        }

                        addCave0Jobs(passA, room, carverIdx, portals.get(a), portals.get(b), null,
                                (float) Math.toRadians(24.0), a == b ? "c0-2Pm" : "c0-2P", -1.0, 20.8, -1, 19);

                        if (allowPassB) {
                            addCave0Jobs(passB, room, carverIdx, portals.get(a), portals.get(b), null,
                                    (float) Math.toRadians(24.0), a == b ? "c0-2Pmb" : "c0-2Pb", 20.8, 22.8, -1, 19);
                            addCave0Jobs(passB, room, carverIdx, portals.get(a), portals.get(b), null,
                                    (float) Math.toRadians(36.0), a == b ? "c0-2Pm36" : "c0-2P36", -1.0, 22.0, -1, 19);

                            // biased t0 tunnel consumes 2 extra floats shifting t1 yaw from offset 19 to 21
                            if (room.score() >= 0.88 && a != b) {
                                addCave0Jobs(passB, room, carverIdx, portals.get(a), portals.get(b), null,
                                        (float) Math.toRadians(24.0), "c0-2P-B", -1.0, 21.8, -1, 21);
                            }
                        }
                    }
                }

                for (int a = 0; a < portalCount; a++) {
                    addCave0Jobs(passA, room, carverIdx, portals.get(a), null, null,
                            (float) Math.toRadians(24.0), "c0-1P", -1.0, 20.5, -1, 19);

                    if (allowPassB) {
                        addCave0Jobs(passB, room, carverIdx, portals.get(a), null, null,
                                (float) Math.toRadians(24.0), "c0-1Pb", 20.5, 22.8, -1, 19);
                    }

                    if (portalCount <= 2 && room.score() >= 0.88) {
                        addCave0Jobs(passA, room, carverIdx, portals.get(a), null, null,
                                (float) Math.toRadians(24.0), "c0-1P-T1", -1.0, 21.2, 1, 19);
                        addCave0Jobs(passB, room, carverIdx, portals.get(a), null, null,
                                (float) Math.toRadians(28.0), "c0-1P-T1b", 21.2, 23.2, 1, 19);
                    }
                }

                if (room.score() >= 0.87) {
                    addCave0Jobs(passA, room, carverIdx, null, null, null, 0.0f, "c0-0P", -1.0, 22.0, -1, 19);
                    addCave0Jobs(passB, room, carverIdx, null, null, null, 0.0f, "c0-0Pb", 22.0, 23.3, -1, 19);
                }

                if (portalCount >= 3 && room.score() >= 0.86) {
                    final int triCount = (portalCount == 3 || room.score() >= 0.90) ? 3 : 0;
                    for (int a = 0; a < triCount; a++) {
                        for (int b = 0; b < triCount; b++) {
                            if (b == a) {
                                continue;
                            }
                            final int c = 3 - a - b;
                            addCave0Jobs(passA, room, carverIdx, portals.get(a), portals.get(b), portals.get(c),
                                    (float) Math.toRadians(22.0), "c0-3P", -1.0, 21.5, -1, 19);
                            addCave0Jobs(passB, room, carverIdx, portals.get(a), portals.get(b), portals.get(c),
                                    (float) Math.toRadians(28.0), "c0-3Pb", 21.5, 22.4, -1, 19);
                        }
                    }
                }
            }

            // any cave jobs solve for local room state then step backward up to 520 lcg calls to find chunk seed
            for (int a = 0; a < portalCount; a++) {
                for (int b = 0; b < portalCount; b++) {
                    if (a == b && portals.get(a).voxelCount() < 35) {
                        continue;
                    }

                    addAnyCaveJobs(passA, room, portals.get(a), portals.get(b), null,
                            (float) Math.toRadians(24.0), a == b ? "any-2Pm" : "any-2P", -1.0, 20.8, -1, 19);

                    if (allowPassB) {
                        addAnyCaveJobs(passB, room, portals.get(a), portals.get(b), null,
                                (float) Math.toRadians(24.0), a == b ? "any-2Pmb" : "any-2Pb", 20.8, 23.4, -1, 19);
                        addAnyCaveJobs(passB, room, portals.get(a), portals.get(b), null,
                                (float) Math.toRadians(36.0), a == b ? "any-2Pm36" : "any-2P36", -1.0, 22.3, -1, 19);

                        if (room.score() >= 0.88 && a != b) {
                            addAnyCaveJobs(passB, room, portals.get(a), portals.get(b), null,
                                    (float) Math.toRadians(24.0), "any-2P-B", -1.0, 22.2, -1, 21);
                        }
                    }
                }
            }

            if (portalCount >= 3 && room.score() >= 0.86) {
                final int triCount = (portalCount == 3 || room.score() >= 0.90) ? 3 : 0;
                for (int a = 0; a < triCount; a++) {
                    for (int b = 0; b < triCount; b++) {
                        if (b == a) {
                            continue;
                        }
                        final int c = 3 - a - b;
                        addAnyCaveJobs(passA, room, portals.get(a), portals.get(b), portals.get(c),
                                (float) Math.toRadians(24.0), "any-3P", -1.0, 21.2, -1, 19);
                        addAnyCaveJobs(passB, room, portals.get(a), portals.get(b), portals.get(c),
                                (float) Math.toRadians(28.0), "any-3Pb", 21.2, 22.4, -1, 19);
                    }
                }
            }

            for (int a = 0; a < portalCount; a++) {
                addAnyCaveJobs(passA, room, portals.get(a), null, null,
                        (float) Math.toRadians(24.0), "any-1P", -1.0, 20.5, -1, 19);

                if (allowPassB) {
                    addAnyCaveJobs(passB, room, portals.get(a), null, null,
                            (float) Math.toRadians(28.0), "any-1Pb", 20.5, 22.6, -1, 19);
                }

                if (portalCount <= 2 && room.score() >= 0.90) {
                    addAnyCaveJobs(passA, room, portals.get(a), null, null,
                            (float) Math.toRadians(24.0), "any-1P-T1", -1.0, 21.5, 1, 19);
                    addAnyCaveJobs(passB, room, portals.get(a), null, null,
                            (float) Math.toRadians(28.0), "any-1P-T1b", 21.5, 23.5, 1, 19);
                }
            }

            if (room.score() >= 0.88) {
                addAnyCaveJobs(passB, room, null, null, null, 0.0f, "any-0P", -1.0, 23.0, -1, 19);
            }
        }

        // rank high quality rooms cave 0 jobs and smallest expected candidate boxes first
        final Comparator<SolveJob> byPriority = Comparator.comparingDouble(
                job -> job.estExp() - (job.carverIndex() >= 0 ? 0.8 : 0.0) - 18.0 * (job.room().score() - 0.85));
        passA.sort(byPriority);
        passB.sort(byPriority);

        final CrackResult result = runJobsParallel(passA, grid, center, radius, hashedSeed, startNs, PASS_A_MAX_NODES, externalCancel, log);
        if (result != null || externalCancel.getAsBoolean()) {
            return result;
        }

        return runJobsParallel(passB, grid, center, radius, hashedSeed, startNs, PASS_B_MAX_NODES, externalCancel, log);
    }

    private static void addCave0Jobs(final List<SolveJob> out, final RoomScanner.FittedRoom room, final int carverIdx,
                                     final RoomScanner.TunnelPortal portal0, final RoomScanner.TunnelPortal portal1,
                                     final RoomScanner.TunnelPortal portal2,
                                     final float yawTolRad, final String mode, final double minEstExp, final double maxEstExp,
                                     final int exactTunnels, final int t1Offset) {
        final float prob = (carverIdx == 0) ? 0.15f : 0.07f;
        if (room.y() < -56 || room.y() > ((carverIdx == 0) ? 180 : 47)) {
            return;
        }

        // step 1 is start chunk steps 2 to 4 cave count so room starts at base offset 4
        addJobsCommon(out, room, carverIdx, prob, 4, portal0, portal1, portal2,
                yawTolRad, mode, minEstExp, maxEstExp, exactTunnels, t1Offset);
    }

    private static void addAnyCaveJobs(final List<SolveJob> out, final RoomScanner.FittedRoom room,
                                       final RoomScanner.TunnelPortal portal0, final RoomScanner.TunnelPortal portal1,
                                       final RoomScanner.TunnelPortal portal2,
                                       final float yawTolRad, final String mode, final double minEstExp, final double maxEstExp,
                                       final int exactTunnels, final int t1Offset) {
        if (room.y() < -56 || room.y() > 180) {
            return;
        }

        addJobsCommon(out, room, -1, 0.0f, 0, portal0, portal1, portal2,
                yawTolRad, mode, minEstExp, maxEstExp, exactTunnels, t1Offset);
    }

    private static void addJobsCommon(final List<SolveJob> out, final RoomScanner.FittedRoom room,
                                      final int carverIdx, final float prob, final int baseOffset,
                                      final RoomScanner.TunnelPortal portal0, final RoomScanner.TunnelPortal portal1,
                                      final RoomScanner.TunnelPortal portal2,
                                      final float yawTolRad, final String mode, final double minEstExp, final double maxEstExp,
                                      final int exactTunnels, final int t1Offset) {
        final int localX = room.x() & 15;
        final int localZ = room.z() & 15;

        // invert vanilla uniform float ranges back to [0 1] with small padding for voxel quantization
        // floor = -1.0 + u * 0.6  yscale = 0.1 + u * 0.8  h = 1.5 + sin(pi/2) * (1.0 + u * 6.0)
        final float floorLo = clamp01((float) ((room.floorLo() - 0.025 + 1.0) / 0.6));
        final float floorHi = clamp01((float) ((room.floorHi() + 0.005 + 1.0) / 0.6));
        final float yScaleLo = clamp01((float) ((room.yScaleLo() - 0.003 - 0.1) / 0.8));
        final float yScaleHi = clamp01((float) ((room.yScaleHi() + 0.003 - 0.1) / 0.8));
        final float thickLo = clamp01((float) (((room.hLo() - 1.5) / ROOM_SIN - 0.004 - 1.0) / 6.0));
        final float thickHi = clamp01((float) (((room.hHi() - 1.5) / ROOM_SIN + 0.004 - 1.0) / 6.0));

        final List<float[]> yaw0Ranges = (portal0 != null) ? yawIntervals(portal0.yaw(), yawTolRad) : List.of(new float[]{-1, -1});
        final List<float[]> yaw1Ranges = (portal1 != null) ? yawIntervals(portal1.yaw(), yawTolRad) : List.of(new float[]{-1, -1});
        final List<float[]> yaw2Ranges = (portal2 != null) ? yawIntervals(portal2.yaw(), yawTolRad) : List.of(new float[]{-1, -1});

        for (final float[] range0 : yaw0Ranges) {
            for (final float[] range1 : yaw1Ranges) {
                for (final float[] range2 : yaw2Ranges) {
                    final List<FastLcgSolver.Constraint> constraints = new ArrayList<>(8);

                    if (carverIdx >= 0) {
                        constraints.add(floatConstraint(1, 0.0f, prob));
                    }
                    constraints.add(pow2IntConstraint(baseOffset + 1, 16, localX));
                    constraints.add(pow2IntConstraint(baseOffset + 3, 16, localZ));

                    int coreDims = constraints.size() + 2
                            + (exactTunnels >= 1 ? 1 : 0)
                            + (range0[0] >= 0 ? 1 : 0)
                            + (range1[0] >= 0 ? 1 : 0)
                            + (range2[0] >= 0 ? 1 : 0);

                    // pack is room and floor level into remaining lattice dimensions up to dim 8
                    if (coreDims < 8) {
                        constraints.add(pow2IntConstraint(baseOffset + 7, 4, 0));
                        coreDims++;
                    }
                    if (floorHi - floorLo <= 0.65f && coreDims < 8) {
                        constraints.add(floatConstraint(baseOffset + 6, floorLo, floorHi));
                    }

                    constraints.add(floatConstraint(baseOffset + 8, yScaleLo, yScaleHi));
                    constraints.add(floatConstraint(baseOffset + 9, thickLo, thickHi));

                    if (exactTunnels >= 1 && exactTunnels <= 4 && constraints.size() < 8) {
                        constraints.add(pow2IntConstraint(baseOffset + 10, 4, exactTunnels - 1));
                    }
                    if (range0[0] >= 0) {
                        constraints.add(floatConstraint(baseOffset + 11, range0[0], range0[1]));
                    }
                    if (range1[0] >= 0) {
                        constraints.add(floatConstraint(baseOffset + t1Offset, range1[0], range1[1]));
                    }
                    if (range2[0] >= 0) {
                        constraints.add(floatConstraint(baseOffset + t1Offset + 8, range2[0], range2[1]));
                    }

                    // estimate log2 of expected surviving candidates as 48 minus total constrained entropy bits
                    double totalBits = 0.0;
                    for (final FastLcgSolver.Constraint c : constraints) {
                        totalBits += bitsOf((double) (c.hi() - c.lo() + 1L) / (double) (1L << 48));
                    }

                    final double estExp = 48.0 - totalBits;
                    if (estExp > minEstExp && estExp <= maxEstExp) {
                        out.add(new SolveJob(room, carverIdx, mode, constraints.toArray(new FastLcgSolver.Constraint[0]), estExp));
                    }
                }
            }
        }
    }

    private static CrackResult runJobsParallel(final List<SolveJob> jobs, final RoomScanner.OpenGrid grid,
                                               final ChunkPos center, final int radius, final OptionalLong hashedSeed,
                                               final long startNs, final long maxNodes,
                                               final BooleanSupplier externalCancel, final Consumer<String> log) {
        if (jobs.isEmpty()) {
            return null;
        }

        final int threadCount = Math.max(1, Math.min(jobs.size(), Runtime.getRuntime().availableProcessors()));
        final AtomicReference<CrackResult> found = new AtomicReference<>(null);
        final AtomicInteger nextJobIdx = new AtomicInteger(0);
        final long deadlineNs = startNs + MAX_WALL_MS * 1_000_000L;
        final BooleanSupplier shouldStop = () -> found.get() != null || externalCancel.getAsBoolean() || System.nanoTime() > deadlineNs;

        final Runnable worker = () -> {
            while (!shouldStop.getAsBoolean()) {
                final int idx = nextJobIdx.getAndIncrement();
                if (idx >= jobs.size()) {
                    break;
                }

                final SolveJob job = jobs.get(idx);
                final RoomScanner.FittedRoom room = job.room();
                final int jobIndex = job.carverIndex();
                final int targetDy = room.y() - (-56);
                final int localX = room.x() & 15;
                final int localZ = room.z() & 15;
                final int minTunnelStep = Math.max(7, (int) Math.ceil(room.hHi()) + 2);

                final long subStartNs = System.nanoTime();
                final AtomicInteger checked = new AtomicInteger(0);
                final AtomicInteger yHits = new AtomicInteger(0);
                final AtomicInteger tunnelHits = new AtomicInteger(0);

                final long jobMaxNodes = Math.min(maxNodes, Math.max(5_000_000L, (long) (Math.pow(2.0, job.estExp()) * 16.0)));

                final long nodes = FastLcgSolver.solve(job.constraints(), jobMaxNodes, shouldStop, candState -> {
                    checked.incrementAndGet();

                    if (jobIndex >= 0) {
                        final float prob = (jobIndex == 0) ? 0.15f : 0.07f;
                        final int yBound = (jobIndex == 0) ? 237 : 104;
                        if (!verifyChunkSeedFast(grid, candState, room.cx(), room.cz(), prob, yBound, targetDy,
                                localX, localZ, minTunnelStep, yHits)) {
                            return false;
                        }
                        tunnelHits.incrementAndGet();
                        return tryConfirmChunkSeed(candState, jobIndex, grid, center, radius, room, hashedSeed, startNs, found);
                    }

                    // any cave mode validates local room state then steps backward with lcg mult inv to recover chunk seed
                    final int matchMask = verifyRoomStateFast(grid, candState, room.cx(), room.cz(), room.y(),
                            targetDy, localX, localZ, minTunnelStep, yHits);
                    if (matchMask == 0) {
                        return false;
                    }
                    tunnelHits.incrementAndGet();

                    for (int carverIdx = 0; carverIdx <= 1; carverIdx++) {
                        if ((matchMask & (1 << carverIdx)) == 0) {
                            continue;
                        }

                        final float prob = (carverIdx == 0) ? 0.15f : 0.07f;
                        final int yBound = (carverIdx == 0) ? 237 : 104;
                        long backState = candState;

                        for (int stepBack = 1; stepBack <= 520; stepBack++) {
                            backState = ((backState - LCG_ADD) * LCG_MULT_INV) & MASK48;
                            final long afterStartRoll = (backState * LCG_MULT + LCG_ADD) & MASK48;
                            if (((int) (afterStartRoll >>> 24)) * 5.9604645E-8f > prob) {
                                continue;
                            }

                            if (reachesRoomState(afterStartRoll, yBound, candState)) {
                                if (tryConfirmChunkSeed(backState, carverIdx, grid, center, radius, room, hashedSeed, startNs, found)) {
                                    return true;
                                }
                            }
                        }
                    }

                    return false;
                });

                final long subMs = (System.nanoTime() - subStartNs) / 1_000_000L;
                if (log != null && (found.get() != null || subMs >= 200)) {
                    log.accept(String.format("  [SOLVE] room=(%d,%d,%d) idx=%d d=%d mode=%s est=2^%.1f nodes=%d chk=%d yH=%d tH=%d (%dms)",
                            room.x(), room.y(), room.z(), jobIndex, job.constraints().length, job.mode(),
                            job.estExp(), nodes, checked.get(), yHits.get(), tunnelHits.get(), subMs));
                }
            }
        };

        if (threadCount == 1) {
            worker.run();
        } else {
            final ExecutorService pool = Executors.newFixedThreadPool(threadCount, runnable -> {
                final Thread thread = new Thread(runnable, "carver-crack");
                thread.setDaemon(true);
                return thread;
            });

            try {
                final List<Future<?>> futures = new ArrayList<>(threadCount);
                for (int i = 0; i < threadCount; i++) {
                    futures.add(pool.submit(worker));
                }
                for (final Future<?> future : futures) {
                    try {
                        future.get();
                    } catch (final Exception ignored) {
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }

        return found.get();
    }

    private static boolean tryConfirmChunkSeed(final long internalChunkSeed, final int carverIdx,
                                               final RoomScanner.OpenGrid grid, final ChunkPos center, final int radius,
                                               final RoomScanner.FittedRoom room, final OptionalLong hashedSeed,
                                               final long startNs, final AtomicReference<CrackResult> found) {
        // invert java random set seed xor scramble before reversing set large feature seed
        final long unscrambled = (internalChunkSeed ^ LCG_MULT) & MASK48;
        final List<Long> seedPlusIdxList = LargeFeatureSeedInverter.invert(unscrambled, room.cx(), room.cz());

        for (final long candPlusIdx : seedPlusIdxList) {
            final long worldSeed48 = (candPlusIdx - carverIdx) & MASK48;
            final int[] cross = verifyCrossChunk(grid, center, radius, worldSeed48, room.cx(), room.cz());
            final int totalVoxels = cross[1];
            final double matchRatio = totalVoxels > 0 ? (double) cross[0] / totalVoxels : 0.0;

            if (totalVoxels >= 100 && matchRatio >= 0.78) {
                OptionalLong seed64 = OptionalLong.empty();
                if (hashedSeed.isPresent()) {
                    final long targetHash = hashedSeed.getAsLong();
                    for (int upper16 = 0; upper16 < 65536; upper16++) {
                        final long fullSeed = (((long) upper16) << 48) | worldSeed48;
                        if (BiomeManager.obfuscateSeed(fullSeed) == targetHash) {
                            seed64 = OptionalLong.of(fullSeed);
                            break;
                        }
                    }
                }

                final long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                found.compareAndSet(null, new CrackResult(worldSeed48, seed64, room, carverIdx, matchRatio, totalVoxels, elapsedMs));
                return true;
            }
        }

        return false;
    }

    private static boolean reachesRoomState(long state, final int yBound, final long targetRoomState) {
        final int b1 = fastNextInt(state, 15);
        state = fastAdvanceInt(state, 15);
        final int b2 = fastNextInt(state, b1 + 1);
        state = fastAdvanceInt(state, b1 + 1);
        final int caveCount = fastNextInt(state, b2 + 1);
        state = fastAdvanceInt(state, b2 + 1);

        for (int cave = 0; cave < caveCount; cave++) {
            if (state == targetRoomState) {
                return true;
            }

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = fastAdvanceInt(state, yBound);
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;

            int tunnels = 1;
            if ((state >>> 46) == 0) {
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                tunnels += (int) (state >>> 46);
            }

            for (int i = 0; i < tunnels; i++) {
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;

                final int bias = fastNextInt(state, 10);
                state = fastAdvanceInt(state, 10);
                if (bias == 0) {
                    state = (state * LCG_MULT + LCG_ADD) & MASK48;
                    state = (state * LCG_MULT + LCG_ADD) & MASK48;
                }

                state = fastAdvanceInt(state, 28);
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
            }
        }

        return false;
    }

    private static int verifyRoomStateFast(final RoomScanner.OpenGrid grid, final long roomState,
                                           final int chunkX, final int chunkZ, final int roomY, final int targetDy,
                                           final int expectDx, final int expectDz, final int minTunnelStep,
                                           final AtomicInteger yHits) {
        final long afterDx = ((roomState & MASK48) * LCG_MULT + LCG_ADD) & MASK48;
        if ((int) (afterDx >>> 44) != expectDx) {
            return 0;
        }

        // check both y bound 237 for cave and y bound 104 for extra underground against the same next(31) roll
        final long afterY = (afterDx * LCG_MULT + LCG_ADD) & MASK48;
        final int sample = (int) (afterY >>> 17);
        final boolean matchIdx0 = (sample - (sample % 237) + 236 >= 0) ? ((sample % 237) == targetDy) : (fastNextInt(afterDx, 237) == targetDy);
        final boolean matchIdx1 = (roomY <= 47) && ((sample - (sample % 104) + 103 >= 0) ? ((sample % 104) == targetDy) : (fastNextInt(afterDx, 104) == targetDy));
        if (!matchIdx0 && !matchIdx1) {
            return 0;
        }

        int mask = 0;
        if (matchIdx0) {
            final long nextState = fastAdvanceInt(afterDx, 237);
            if (verifyRoomAfterY(grid, nextState, chunkX, chunkZ, roomY, expectDx, expectDz, minTunnelStep, yHits)) {
                mask |= 1;
            }
        }

        if (matchIdx1) {
            final long nextState = fastAdvanceInt(afterDx, 104);
            if (matchIdx0 && nextState == fastAdvanceInt(afterDx, 237)) {
                if ((mask & 1) != 0) {
                    mask |= 2;
                }
            } else if (verifyRoomAfterY(grid, nextState, chunkX, chunkZ, roomY, expectDx, expectDz, minTunnelStep, yHits)) {
                mask |= 2;
            }
        }

        return mask;
    }

    private static boolean verifyRoomAfterY(final RoomScanner.OpenGrid grid, long state, final int chunkX, final int chunkZ,
                                            final int roomY, final int expectDx, final int expectDz,
                                            final int minTunnelStep, final AtomicInteger yHits) {
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        if ((int) (state >>> 44) != expectDz) {
            return false;
        }
        yHits.incrementAndGet();

        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        final double horizMul = 0.7 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.7;
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        final double vertMul = 0.8 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.5;
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        final double floorLevel = -1.0 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.6;

        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        if ((state >>> 46) != 0) {
            return false;
        }

        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        final int tunnels = 1 + (int) (state >>> 46);

        final double startX = (chunkX << 4) + expectDx;
        final double startY = roomY;
        final double startZ = (chunkZ << 4) + expectDz;

        int totalHits = 0;
        int totalChecked = 0;

        for (int i = 0; i < tunnels; i++) {
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float yaw = ((int) (state >>> 24)) * 5.9604645E-8f * TWO_PI;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float pitch = (((int) (state >>> 24)) * 5.9604645E-8f - 0.5f) / 4.0f;

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float thick1 = ((int) (state >>> 24)) * 5.9604645E-8f;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float thick2 = ((int) (state >>> 24)) * 5.9604645E-8f;
            float thickness = thick1 * 2.0f + thick2;

            final int bias = fastNextInt(state, 10);
            state = fastAdvanceInt(state, 10);
            if (bias == 0) {
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                final float bias1 = ((int) (state >>> 24)) * 5.9604645E-8f;
                state = (state * LCG_MULT + LCG_ADD) & MASK48;
                final float bias2 = ((int) (state >>> 24)) * 5.9604645E-8f;
                thickness *= bias1 * bias2 * 3.0f + 1.0f;
            }

            final int distSub = fastNextInt(state, 28);
            state = fastAdvanceInt(state, 28);
            final int dist = 112 - distSub;

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final int seedHi = (int) (state >>> 16);
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final int seedLo = (int) (state >>> 16);
            final long tunnelSeed = ((long) seedHi << 32) + (long) seedLo;

            final int[] score = scoreTunnelCenterline(grid, tunnelSeed, startX, startY, startZ,
                    horizMul, vertMul, thickness, yaw, pitch, dist, floorLevel, minTunnelStep);
            totalHits += score[0];
            totalChecked += score[1];

            // tolerate partial blockage by geodes structures or player builds on one tunnel
            if (score[1] >= 18 && (double) score[0] / score[1] < 0.45) {
                return false;
            }
        }

        return (totalChecked >= 20 && (double) totalHits / totalChecked >= 0.72)
                || (tunnels == 1 && totalChecked >= 12 && (double) totalHits / totalChecked >= 0.85);
    }

    public static String diagnoseTrueSeed(final RoomScanner.OpenGrid grid, final ChunkPos center, final int radius,
                                          final long trueWorldSeed, final RoomScanner.FittedRoom room, final int carverIdx) {
        final long trueChunkSeed = LargeFeatureSeedInverter.forward(trueWorldSeed + carverIdx, room.cx(), room.cz());
        final long internal = (trueChunkSeed ^ LCG_MULT) & MASK48;
        final float prob = (carverIdx == 0) ? 0.15f : 0.07f;
        final int yBound = (carverIdx == 0) ? 237 : 104;
        final int targetDy = room.y() - (-56);
        final int minStep = Math.max(7, (int) Math.ceil(room.hHi()) + 2);

        final boolean fastOk = verifyChunkSeedFast(grid, internal, room.cx(), room.cz(), prob, yBound, targetDy,
                room.x() & 15, room.z() & 15, minStep, new AtomicInteger());
        final List<Long> inverted = LargeFeatureSeedInverter.invert(trueChunkSeed, room.cx(), room.cz());
        final boolean invertHasSeed = inverted.contains((trueWorldSeed + carverIdx) & MASK48);
        final int[] cross = verifyCrossChunk(grid, center, radius, trueWorldSeed & MASK48, room.cx(), room.cz());

        long state = internal;
        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        final float pVal = ((int) (state >>> 24)) * 5.9604645E-8f;
        final int b1 = fastNextInt(state, 15); state = fastAdvanceInt(state, 15);
        final int b2 = fastNextInt(state, b1 + 1); state = fastAdvanceInt(state, b1 + 1);
        final int caveCount = fastNextInt(state, b2 + 1); state = fastAdvanceInt(state, b2 + 1);
        state = (state * LCG_MULT + LCG_ADD) & MASK48; final int gotDx = (int) (state >>> 44);
        final int gotDy = fastNextInt(state, yBound); state = fastAdvanceInt(state, yBound);
        state = (state * LCG_MULT + LCG_ADD) & MASK48; final int gotDz = (int) (state >>> 44);

        final StringBuilder tunnelDiag = new StringBuilder();
        if (pVal <= prob && caveCount > 0 && gotDx == (room.x() & 15) && gotDy == targetDy && gotDz == (room.z() & 15)) {
            state = (state * LCG_MULT + LCG_ADD) & MASK48; final double horizMul = 0.7 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.7;
            state = (state * LCG_MULT + LCG_ADD) & MASK48; final double vertMul = 0.8 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.5;
            state = (state * LCG_MULT + LCG_ADD) & MASK48; final double floorLevel = -1.0 + ((int) (state >>> 24)) * 5.9604645E-8f * 0.6;
            state = (state * LCG_MULT + LCG_ADD) & MASK48; final int isRoom = (int) (state >>> 46);
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final int tunnels = 1 + (int) (state >>> 46);

            tunnelDiag.append(" isR=").append(isRoom).append(" T=").append(tunnels);
            for (int i = 0; i < tunnels; i++) {
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final float yaw = ((int) (state >>> 24)) * 5.9604645E-8f * TWO_PI;
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final float pitch = (((int) (state >>> 24)) * 5.9604645E-8f - 0.5f) / 4.0f;
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final float thick1 = ((int) (state >>> 24)) * 5.9604645E-8f;
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final float thick2 = ((int) (state >>> 24)) * 5.9604645E-8f;
                float thickness = thick1 * 2.0f + thick2;

                final int bias = fastNextInt(state, 10); state = fastAdvanceInt(state, 10);
                if (bias == 0) {
                    state = (state * LCG_MULT + LCG_ADD) & MASK48; final float bias1 = ((int) (state >>> 24)) * 5.9604645E-8f;
                    state = (state * LCG_MULT + LCG_ADD) & MASK48; final float bias2 = ((int) (state >>> 24)) * 5.9604645E-8f;
                    thickness *= bias1 * bias2 * 3.0f + 1.0f;
                }

                final int dist = 112 - fastNextInt(state, 28); state = fastAdvanceInt(state, 28);
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final int seedHi = (int) (state >>> 16);
                state = (state * LCG_MULT + LCG_ADD) & MASK48; final int seedLo = (int) (state >>> 16);
                final long tunnelSeed = ((long) seedHi << 32) + (long) seedLo;

                final int[] score = scoreTunnelCenterline(grid, tunnelSeed, room.x(), room.y(), room.z(),
                        horizMul, vertMul, thickness, yaw, pitch, dist, floorLevel, minStep);
                tunnelDiag.append(String.format(" t%d=%d/%d", i, score[0], score[1]));
            }
        }

        return String.format("room=(%d,%d,%d) idx=%d vFast=%s%s invHas=%s(%d) cross=%d/%d(%.1f%%)",
                room.x(), room.y(), room.z(), carverIdx, fastOk, tunnelDiag, invertHasSeed, inverted.size(),
                cross[0], cross[1], cross[1] > 0 ? 100.0 * cross[0] / cross[1] : 0.0);
    }

    private static boolean verifyChunkSeedFast(final RoomScanner.OpenGrid grid, final long internalSeed,
                                               final int chunkX, final int chunkZ, final float prob,
                                               final int yBound, final int targetDy, final int expectDx,
                                               final int expectDz, final int minTunnelStep, final AtomicInteger yHits) {
        long state = internalSeed & MASK48;

        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        if (((int) (state >>> 24)) * 5.9604645E-8f > prob) {
            return false;
        }

        final int b1 = fastNextInt(state, 15);
        state = fastAdvanceInt(state, 15);
        final int b2 = fastNextInt(state, b1 + 1);
        state = fastAdvanceInt(state, b1 + 1);
        final int caveCount = fastNextInt(state, b2 + 1);
        state = fastAdvanceInt(state, b2 + 1);
        if (caveCount <= 0) {
            return false;
        }

        state = (state * LCG_MULT + LCG_ADD) & MASK48;
        if ((int) (state >>> 44) != expectDx) {
            return false;
        }

        final int dy = fastNextInt(state, yBound);
        state = fastAdvanceInt(state, yBound);
        if (dy != targetDy) {
            return false;
        }

        return verifyRoomAfterY(grid, state, chunkX, chunkZ, -56 + dy, expectDx, expectDz, minTunnelStep, yHits);
    }

    private static int fastNextInt(long state, final int bound) {
        if ((bound & (bound - 1)) == 0) {
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            return (int) (((long) bound * (state >>> 17)) >>> 31);
        }

        int sample, mod;
        do {
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            sample = (int) (state >>> 17);
            mod = sample % bound;
        } while (sample - mod + (bound - 1) < 0);

        return mod;
    }

    private static long fastAdvanceInt(long state, final int bound) {
        if ((bound & (bound - 1)) == 0) {
            return (state * LCG_MULT + LCG_ADD) & MASK48;
        }

        int sample, mod;
        do {
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            sample = (int) (state >>> 17);
            mod = sample % bound;
        } while (sample - mod + (bound - 1) < 0);

        return state;
    }

    private static int[] scoreTunnelCenterline(final RoomScanner.OpenGrid grid, final long tunnelSeed,
                                               double x, double y, double z,
                                               final double horizMul, final double vertMul, final float thickness,
                                               float yaw, float pitch, final int dist, final double floorLevel,
                                               final int minStep) {
        long state = (tunnelSeed ^ LCG_MULT) & MASK48;

        final int splitPoint = fastNextInt(state, dist / 2) + dist / 4;
        state = fastAdvanceInt(state, dist / 2);
        final boolean steep = fastNextInt(state, 6) == 0;
        state = fastAdvanceInt(state, 6);

        float yawVel = 0.0f;
        float pitchVel = 0.0f;
        int hits = 0;
        int total = 0;
        final int maxSteps = Math.min(dist, 65);

        for (int step = 0; step < maxSteps; step++) {
            final double baseRadius = 1.5 + (double) (Mth.sin((float) Math.PI * (float) step / (float) dist) * thickness);
            final float cosPitch = Mth.cos(pitch);

            x += (double) (Mth.cos(yaw) * cosPitch);
            y += (double) Mth.sin(pitch);
            z += (double) (Mth.sin(yaw) * cosPitch);

            pitch *= steep ? 0.92f : 0.7f;
            pitch += pitchVel * 0.1f;
            yaw += yawVel * 0.1f;
            pitchVel *= 0.9f;
            yawVel *= 0.75f;

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float p1 = ((int) (state >>> 24)) * 5.9604645E-8f;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float p2 = ((int) (state >>> 24)) * 5.9604645E-8f;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float p3 = ((int) (state >>> 24)) * 5.9604645E-8f;
            pitchVel += (p1 - p2) * p3 * 2.0f;

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float y1 = ((int) (state >>> 24)) * 5.9604645E-8f;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float y2 = ((int) (state >>> 24)) * 5.9604645E-8f;
            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            final float y3 = ((int) (state >>> 24)) * 5.9604645E-8f;
            yawVel += (y1 - y2) * y3 * 4.0f;

            if (step == splitPoint && thickness > 1.0f) {
                break;
            }

            state = (state * LCG_MULT + LCG_ADD) & MASK48;
            if ((state >>> 46) == 0) {
                continue;
            }

            if (step >= minStep) {
                final double effH = baseRadius * horizMul;
                final double effV = baseRadius * vertMul;
                if (effH >= 1.2 && effV >= 1.2) {
                    // carve ellipsoid vertical offset yd = (wy - 0.5 - y) / v centers cleanly at floor(y + 1)
                    final int worldX = Mth.floor(x);
                    final int worldY = Mth.floor(y + 1.0);
                    final int worldZ = Mth.floor(z);

                    final byte cell = grid.get(worldX, worldY, worldZ);
                    if (cell >= 0) {
                        total++;
                        if (cell == 1) {
                            hits++;
                        }
                    }
                }
            }
        }

        return new int[]{hits, total};
    }

    public static int[] verifyCrossChunk(final RoomScanner.OpenGrid grid, final ChunkPos center, final int radius,
                                         final long worldSeed48, final int excludeChunkX, final int excludeChunkZ) {
        final WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        int hits = 0;
        int total = 0;

        for (int dcx = -radius; dcx <= radius; dcx++) {
            for (int dcz = -radius; dcz <= radius; dcz++) {
                final int chunkX = VersionCompat.chunkX(center) + dcx;
                final int chunkZ = VersionCompat.chunkZ(center) + dcz;
                if (chunkX == excludeChunkX && chunkZ == excludeChunkZ) {
                    continue;
                }

                for (int carverIdx = 0; carverIdx <= 1; carverIdx++) {
                    final float prob = (carverIdx == 0) ? 0.15f : 0.07f;
                    final int yBound = (carverIdx == 0) ? 237 : 104;

                    rand.setLargeFeatureSeed(worldSeed48 + carverIdx, chunkX, chunkZ);
                    if (rand.nextFloat() > prob) {
                        continue;
                    }

                    final int caveCount = rand.nextInt(rand.nextInt(rand.nextInt(15) + 1) + 1);
                    for (int cave = 0; cave < caveCount; cave++) {
                        final double x = (chunkX << 4) + rand.nextInt(16);
                        final double y = -56 + rand.nextInt(yBound);
                        final double z = (chunkZ << 4) + rand.nextInt(16);
                        final double horizMul = 0.7 + rand.nextFloat() * 0.7;
                        final double vertMul = 0.8 + rand.nextFloat() * 0.5;
                        final double floorLevel = -1.0 + rand.nextFloat() * 0.6;

                        int tunnels = 1;
                        if (rand.nextInt(4) == 0) {
                            rand.nextFloat();
                            rand.nextFloat();
                            tunnels += rand.nextInt(4);
                        }

                        for (int i = 0; i < tunnels; i++) {
                            final float yaw = rand.nextFloat() * TWO_PI;
                            final float pitch = (rand.nextFloat() - 0.5f) / 4.0f;
                            float thickness = rand.nextFloat() * 2.0f + rand.nextFloat() * 1.0f;
                            if (rand.nextInt(10) == 0) {
                                thickness *= rand.nextFloat() * rand.nextFloat() * 3.0f + 1.0f;
                            }

                            final int dist = 112 - rand.nextInt(28);
                            final long tunnelSeed = rand.nextLong();
                            final int[] score = scoreTunnelCenterline(grid, tunnelSeed, x, y, z,
                                    horizMul, vertMul, thickness, yaw, pitch, dist, floorLevel, 5);
                            hits += score[0];
                            total += score[1];
                        }
                    }
                }
            }
        }

        return new int[]{hits, total};
    }

    private static List<float[]> yawIntervals(final float yawRad, final float tolRad) {
        final float lo = (yawRad - tolRad) / TWO_PI;
        final float hi = (yawRad + tolRad) / TWO_PI;
        final List<float[]> intervals = new ArrayList<>(2);

        if (lo < 0.0f) {
            intervals.add(new float[]{0.0f, clamp01(hi)});
            intervals.add(new float[]{clamp01(lo + 1.0f), 1.0f});
        } else if (hi > 1.0f) {
            intervals.add(new float[]{clamp01(lo), 1.0f});
            intervals.add(new float[]{0.0f, clamp01(hi - 1.0f)});
        } else {
            intervals.add(new float[]{clamp01(lo), clamp01(hi)});
        }

        return intervals;
    }

    // next float uses top 24 bits so [lo hi] maps to 48 bit interval [floor(lo*2^24)<<24 (ceil(hi*2^24)+1)<<24 - 1]
    private static FastLcgSolver.Constraint floatConstraint(final int step, final float loF, final float hiF) {
        final long lo24 = Math.max(0L, (long) Math.floor(loF * (1 << 24)));
        final long hi24 = Math.min((1L << 24) - 1L, (long) Math.ceil(hiF * (1 << 24)));
        return new FastLcgSolver.Constraint(step, lo24 << 24, ((hi24 + 1L) << 24) - 1L);
    }

    // power of two next int(2^k) uses top k bits of the 48 bit state directly
    private static FastLcgSolver.Constraint pow2IntConstraint(final int step, final int bound, final int value) {
        final int shift = 48 - Integer.numberOfTrailingZeros(bound);
        return new FastLcgSolver.Constraint(step, ((long) value) << shift, (((long) (value + 1)) << shift) - 1L);
    }

    private static double bitsOf(final double fraction) {
        return Math.max(0.0, -Math.log(Math.max(1e-6, fraction)) / Math.log(2.0));
    }

    private static float clamp01(final float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
