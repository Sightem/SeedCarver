package com.example.cracker;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class RoomScanner {
    public static final class OpenGrid {
        public final int minX, minY, minZ;
        public final int sizeX, sizeY, sizeZ;
        private final byte[] open; // 1 open 0 solid negative 1 above surface or unloaded
        private final int[] surfaceY;

        public final int loadedChunks;

        public OpenGrid(final Level level, final ChunkPos center, final int radius) {
            final int pad = radius + 1;
            this.minX = (VersionCompat.chunkX(center) - pad) << 4;
            this.minZ = (VersionCompat.chunkZ(center) - pad) << 4;
            this.sizeX = (2 * pad + 1) << 4;
            this.sizeZ = (2 * pad + 1) << 4;
            this.minY = -63;

            final int maxY = 128;
            this.sizeY = maxY - this.minY + 1;
            this.open = new byte[sizeX * sizeY * sizeZ];
            Arrays.fill(this.open, (byte) -1);
            this.surfaceY = new int[sizeX * sizeZ];
            Arrays.fill(this.surfaceY, Integer.MIN_VALUE);

            int loaded = 0;
            final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

            for (int dcx = -pad; dcx <= pad; dcx++) {
                for (int dcz = -pad; dcz <= pad; dcz++) {
                    final int chunkX = VersionCompat.chunkX(center) + dcx;
                    final int chunkZ = VersionCompat.chunkZ(center) + dcz;

                    // client level hasChunk always returns true so query chunk source directly
                    final LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                    if (chunk == null) {
                        continue;
                    }
                    loaded++;

                    for (int localX = 0; localX < 16; localX++) {
                        final int worldX = (chunkX << 4) + localX;
                        final int gridX = worldX - minX;

                        for (int localZ = 0; localZ < 16; localZ++) {
                            final int worldZ = (chunkZ << 4) + localZ;
                            final int gridZ = worldZ - minZ;

                            // walk down from synced motion blocking heightmap past water and logs to find solid terrain
                            int surfY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ);
                            while (surfY > minY) {
                                cursor.set(worldX, surfY, worldZ);
                                final BlockState topState = chunk.getBlockState(cursor);
                                if (!topState.isAir()
                                        && topState.getFluidState().isEmpty()
                                        && !topState.is(BlockTags.LOGS)
                                        && !topState.getCollisionShape(level, cursor).isEmpty()) {
                                    break;
                                }
                                surfY--;
                            }

                            surfaceY[gridX * sizeZ + gridZ] = surfY;
                            final int topY = Math.min(maxY, surfY - 1);
                            final int columnBase = (gridX * sizeZ + gridZ) * sizeY;

                            for (int worldY = minY; worldY <= topY; worldY++) {
                                cursor.set(worldX, worldY, worldZ);
                                final BlockState state = chunk.getBlockState(cursor);

                                // non colliding blocks and fluids count as carved while solid blocks including anti xray ores stay solid
                                final boolean isOpen = state.isAir()
                                        || !state.getFluidState().isEmpty()
                                        || state.getCollisionShape(level, cursor).isEmpty();
                                open[columnBase + (worldY - minY)] = isOpen ? (byte) 1 : (byte) 0;
                            }
                        }
                    }
                }
            }

            this.loadedChunks = loaded;
        }

        public byte get(final int worldX, final int worldY, final int worldZ) {
            final int gridX = worldX - minX;
            final int gridY = worldY - minY;
            final int gridZ = worldZ - minZ;

            if (gridX < 0 || gridX >= sizeX || gridY < 0 || gridY >= sizeY || gridZ < 0 || gridZ >= sizeZ) {
                return -1;
            }

            return open[(gridX * sizeZ + gridZ) * sizeY + gridY];
        }

        public int getSurfY(final int worldX, final int worldZ) {
            final int gridX = worldX - minX;
            final int gridZ = worldZ - minZ;

            if (gridX < 0 || gridX >= sizeX || gridZ < 0 || gridZ >= sizeZ) {
                return Integer.MIN_VALUE;
            }

            return surfaceY[gridX * sizeZ + gridZ];
        }
    }

    public record TunnelPortal(float yaw, float pitch, int voxelCount) {}

    public record FittedRoom(
            int x, int y, int z,
            int cx, int cz,
            double hLo, double hHi,
            double vLo, double vHi,
            double yScaleLo, double yScaleHi,
            double floorLo, double floorHi,
            double score,
            int ringsUsed,
            List<TunnelPortal> portals
    ) {
        public double estEntropyBits() {
            final double bitsH = Math.log(6.0 / Math.max(1e-4, hHi - hLo)) / Math.log(2.0);
            final double bitsYScale = Math.log(0.8 / Math.max(1e-4, yScaleHi - yScaleLo)) / Math.log(2.0);
            final double bitsFloor = Math.log(0.6 / Math.max(1e-4, floorHi - floorLo)) / Math.log(2.0);
            return Math.max(0, bitsH) + Math.max(0, bitsYScale) + Math.max(0, bitsFloor);
        }
    }

    private RoomScanner() {}

    public static List<FittedRoom> scan(final OpenGrid grid, final ChunkPos center, final int radius) {
        final int scanMinX = (VersionCompat.chunkX(center) - radius) << 4;
        final int scanMaxX = ((VersionCompat.chunkX(center) + radius) << 4) + 15;
        final int scanMinZ = (VersionCompat.chunkZ(center) - radius) << 4;
        final int scanMaxZ = ((VersionCompat.chunkZ(center) + radius) << 4) + 15;

        final List<FittedRoom> results = new ArrayList<>();

        for (int x = scanMinX; x <= scanMaxX; x++) {
            for (int z = scanMinZ; z <= scanMaxZ; z++) {
                final int surfY = grid.getSurfY(x, z);
                if (surfY <= -50) {
                    continue;
                }

                final int maxTopY = Math.min(120, surfY - 3);

                for (int topY = -53; topY <= maxTopY; topY++) {
                    // create room centers horizontally on grid vertex (x + 1 z) so the 4 nearest columns form a 2x2 cap
                    if (grid.get(x, topY, z - 1) != 1 || grid.get(x, topY, z) != 1
                            || grid.get(x + 1, topY, z - 1) != 1 || grid.get(x + 1, topY, z) != 1) {
                        continue;
                    }

                    int ceilingSolid = 0;
                    if (grid.get(x, topY + 1, z - 1) == 0) ceilingSolid++;
                    if (grid.get(x, topY + 1, z) == 0) ceilingSolid++;
                    if (grid.get(x + 1, topY + 1, z - 1) == 0) ceilingSolid++;
                    if (grid.get(x + 1, topY + 1, z) == 0) ceilingSolid++;
                    if (ceilingSolid < 3) {
                        continue;
                    }

                    // layer right under the cap should be mostly open in the inner 4x4
                    int openBelow = 0;
                    for (int offX = -1; offX <= 2; offX++) {
                        for (int offZ = -2; offZ <= 1; offZ++) {
                            if (grid.get(x + offX, topY - 1, z + offZ) == 1) {
                                openBelow++;
                            }
                        }
                    }
                    if (openBelow < 11) {
                        continue;
                    }

                    // walk straight down the 2x2 core until hitting the flat floor cutoff
                    int botY = topY;
                    while (botY > -61) {
                        int coreOpen = 0;
                        if (grid.get(x, botY - 1, z - 1) == 1) coreOpen++;
                        if (grid.get(x, botY - 1, z) == 1) coreOpen++;
                        if (grid.get(x + 1, botY - 1, z - 1) == 1) coreOpen++;
                        if (grid.get(x + 1, botY - 1, z) == 1) coreOpen++;
                        if (coreOpen < 3) {
                            break;
                        }

                        botY--;
                        if (topY - botY > 18) {
                            break;
                        }
                    }

                    final int height = topY - botY + 1;
                    if (height < 3 || height > 17) {
                        continue;
                    }

                    int floorSolid = 0;
                    if (grid.get(x, botY - 1, z - 1) == 0) floorSolid++;
                    if (grid.get(x, botY - 1, z) == 0) floorSolid++;
                    if (grid.get(x + 1, botY - 1, z - 1) == 0) floorSolid++;
                    if (grid.get(x + 1, botY - 1, z) == 0) floorSolid++;
                    if (floorSolid < 3) {
                        continue;
                    }

                    final double symmetry = quickSymmetryScore(grid, x, z, botY, topY);
                    if (symmetry < 0.78) {
                        continue;
                    }

                    final FittedRoom fit = fitRoom(grid, x, z, botY, topY, symmetry);
                    if (fit != null) {
                        results.add(fit);
                    }
                }
            }
        }

        // keep highest scoring detection within a 2 block radius
        results.sort(Comparator.comparingDouble((final FittedRoom r) -> r.score + 0.0002 * Math.min(r.ringsUsed, 300)).reversed());
        final List<FittedRoom> dedup = new ArrayList<>();

        for (final FittedRoom room : results) {
            boolean duplicate = false;
            for (final FittedRoom kept : dedup) {
                if (Math.abs(kept.x - room.x) <= 2 && Math.abs(kept.y - room.y) <= 2 && Math.abs(kept.z - room.z) <= 2) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                dedup.add(room);
            }
        }

        return dedup;
    }

    private static double quickSymmetryScore(final OpenGrid grid, final int x, final int z,
                                             final int botY, final int topY) {
        int consistentRings = 0;
        int totalRings = 0;
        final int maxRadius = 9;
        final int[] ringOpen = new int[360];
        final int[] ringTotal = new int[360];

        // group voxels by 4 * r^2 = (2*offx - 1)^2 + (2*offz + 1)^2 around the grid vertex (x + 1 z)
        // every concentric ring has exact 8 fold d4 symmetry on an unbreached ellipsoid
        for (int worldY = botY; worldY <= topY; worldY++) {
            Arrays.fill(ringOpen, 0);
            Arrays.fill(ringTotal, 0);
            int maxRadiusSq4 = 0;

            for (int offX = -maxRadius; offX <= maxRadius + 1; offX++) {
                final int twiceDx = 2 * offX - 1;
                final int twiceDxSq = twiceDx * twiceDx;

                for (int offZ = -maxRadius; offZ <= maxRadius; offZ++) {
                    final int twiceDz = 2 * offZ + 1;
                    final int radiusSq4 = twiceDxSq + twiceDz * twiceDz;
                    if (radiusSq4 >= 340) {
                        continue;
                    }

                    final byte cell = grid.get(x + offX, worldY, z + offZ);
                    if (cell < 0) {
                        continue;
                    }

                    ringTotal[radiusSq4]++;
                    if (cell == 1) {
                        ringOpen[radiusSq4]++;
                    }
                    if (radiusSq4 > maxRadiusSq4) {
                        maxRadiusSq4 = radiusSq4;
                    }
                }
            }

            int roomRadiusSq4 = 0;
            for (int r2 = 2; r2 <= maxRadiusSq4; r2++) {
                if (ringTotal[r2] >= 4 && ringOpen[r2] * 2 >= ringTotal[r2]) {
                    roomRadiusSq4 = r2;
                }
            }
            if (roomRadiusSq4 == 0) {
                continue;
            }

            final int limitRadiusSq4 = Math.min(339, (int) Math.pow(Math.sqrt(roomRadiusSq4) + 3.0, 2));
            for (int r2 = 2; r2 <= limitRadiusSq4; r2++) {
                if (ringTotal[r2] < 4) {
                    continue;
                }

                totalRings++;
                final double openFraction = (double) ringOpen[r2] / ringTotal[r2];
                if (openFraction >= 0.75 || openFraction <= 0.25) {
                    consistentRings++;
                }
            }
        }

        return totalRings >= 8 ? (double) consistentRings / totalRings : 0.0;
    }

    private static FittedRoom fitRoom(final OpenGrid grid, final int x, final int z,
                                      final int botY, final int topY, final double symmetry) {
        final int layerCount = (topY + 1) - botY + 1;
        final int[][] ringOpen = new int[layerCount][340];
        final int[][] ringTotal = new int[layerCount][340];
        final int maxRadius = 9;

        for (int layer = 0; layer < layerCount; layer++) {
            final int worldY = botY + layer;

            for (int offX = -maxRadius; offX <= maxRadius + 1; offX++) {
                final int twiceDx = 2 * offX - 1;
                final int twiceDxSq = twiceDx * twiceDx;

                for (int offZ = -maxRadius; offZ <= maxRadius; offZ++) {
                    final int twiceDz = 2 * offZ + 1;
                    final int radiusSq4 = twiceDxSq + twiceDz * twiceDz;
                    if (radiusSq4 >= 340) {
                        continue;
                    }

                    final byte cell = grid.get(x + offX, worldY, z + offZ);
                    if (cell < 0) {
                        continue;
                    }

                    ringTotal[layer][radiusSq4]++;
                    if (cell == 1) {
                        ringOpen[layer][radiusSq4]++;
                    }
                }
            }
        }

        // create room horizontal radius h = 1.5 + sin(pi/2) * thickness lies in [2.5 8.5]
        int maxOpenRadiusSq4 = 0;
        for (int layer = 0; layer < layerCount - 1; layer++) {
            for (int r2 = 2; r2 < 340; r2++) {
                if (ringTotal[layer][r2] >= 4 && ringOpen[layer][r2] * 4 >= ringTotal[layer][r2] * 3) {
                    if (r2 > maxOpenRadiusSq4) {
                        maxOpenRadiusSq4 = r2;
                    }
                }
            }
        }

        final double estRadiusH = Math.sqrt(maxOpenRadiusSq4 * 0.25);
        if (estRadiusH < 2.2 || estRadiusH > 8.7) {
            return null;
        }

        FittedRoom bestFit = null;
        double bestScore = -1.0;

        for (int centerY = botY; centerY <= topY; centerY++) {
            // higher majority threshold ignores noisier rings when breaches exist
            final double[] thresholds = {0.75, 0.85};

            for (final double threshold : thresholds) {
                // parameterize ellipsoid r^2/hr^2 + dy^2/vr^2 < 1 linearly in u = 1/hr^2 and w = 1/vr^2
                // keep yscale unconstrained up to 1.5 first so spherical noise caves get rejected instead of pinched
                List<double[]> poly = new ArrayList<>();
                poly.add(new double[]{1.0 / (8.55 * 8.55), 1.0 / (12.8 * 12.8)});
                poly.add(new double[]{1.0 / (2.45 * 2.45), 1.0 / (12.8 * 12.8)});
                poly.add(new double[]{1.0 / (2.45 * 2.45), 1.0 / (0.24 * 0.24)});
                poly.add(new double[]{1.0 / (8.55 * 8.55), 1.0 / (0.24 * 0.24)});

                // since yscale = vr / hr = sqrt(u / w) requiring yscale in [0.08 1.50] gives 0.0064*w <= u <= 2.25*w
                poly = clipPolygon(poly, 1.0, -2.25, 0.0);
                poly = clipPolygon(poly, -1.0, 0.0064, 0.0);

                int ringsUsed = 0;

                for (int layer = 0; layer < layerCount && !poly.isEmpty(); layer++) {
                    final int worldY = botY + layer;
                    final double dy = worldY - 0.5 - centerY;
                    final double dySq = dy * dy;

                    int layerMaxOpen = 0;
                    for (int r2 = 2; r2 < 340; r2++) {
                        if (ringTotal[layer][r2] >= 4 && ringOpen[layer][r2] >= threshold * ringTotal[layer][r2]) {
                            if (r2 <= maxOpenRadiusSq4 + 80) {
                                layerMaxOpen = r2;
                            }
                        }
                    }

                    final int outerCutoff = Math.min(339, (int) Math.pow(Math.sqrt(Math.max(layerMaxOpen, 2)) + 3.5, 2));

                    for (int r2 = 2; r2 <= outerCutoff && !poly.isEmpty(); r2++) {
                        final int total = ringTotal[layer][r2];
                        if (total < 4) {
                            continue;
                        }

                        final double openFraction = (double) ringOpen[layer][r2] / total;
                        final double radiusSq = r2 * 0.25;

                        if (openFraction >= threshold) {
                            // inside ring gives half plane rsq * u + dysq * w <= 1
                            poly = clipPolygon(poly, radiusSq, dySq, 1.0);
                            ringsUsed++;
                        } else if (openFraction <= (1.0 - threshold)) {
                            // outside ring gives half plane -rsq * u - dysq * w <= -1
                            poly = clipPolygon(poly, -radiusSq, -dySq, -1.0);
                            ringsUsed++;
                        }
                    }
                }

                if (poly.isEmpty() || ringsUsed < 10) {
                    continue;
                }

                // reject spherical noise caves geodes and tunnel bulbs whose unconstrained yscale sits near 1 or above
                double rawYScaleMin = Double.POSITIVE_INFINITY;
                double rawYScaleMax = Double.NEGATIVE_INFINITY;
                double rawYScaleSum = 0.0;

                for (final double[] vertex : poly) {
                    final double yScale = Math.sqrt(vertex[0] / vertex[1]);
                    if (yScale < rawYScaleMin) rawYScaleMin = yScale;
                    if (yScale > rawYScaleMax) rawYScaleMax = yScale;
                    rawYScaleSum += yScale;
                }

                final double rawYScaleAvg = rawYScaleSum / poly.size();
                if (rawYScaleMin > 0.905 || (rawYScaleAvg > 0.92 && rawYScaleMax > 0.96)) {
                    continue;
                }

                // clip to create room yscale domain [0.1 0.9] giving 0.01*w <= u <= 0.81*w
                poly = clipPolygon(poly, 1.0, -0.8101, 0.0);
                poly = clipPolygon(poly, -1.0, 0.0099, 0.0);
                if (poly.isEmpty()) {
                    continue;
                }

                double uMin = Double.POSITIVE_INFINITY, uMax = Double.NEGATIVE_INFINITY;
                double vMin = Double.POSITIVE_INFINITY, vMax = Double.NEGATIVE_INFINITY;
                double yScaleMinRaw = Double.POSITIVE_INFINITY, yScaleMaxRaw = Double.NEGATIVE_INFINITY;

                for (final double[] vertex : poly) {
                    if (vertex[0] < uMin) uMin = vertex[0];
                    if (vertex[0] > uMax) uMax = vertex[0];
                    if (vertex[1] < vMin) vMin = vertex[1];
                    if (vertex[1] > vMax) vMax = vertex[1];

                    final double yScale = Math.sqrt(vertex[0] / vertex[1]);
                    if (yScale < yScaleMinRaw) yScaleMinRaw = yScale;
                    if (yScale > yScaleMaxRaw) yScaleMaxRaw = yScale;
                }

                final double hLo = Math.max(2.5, 1.0 / Math.sqrt(uMax));
                final double hHi = Math.min(8.5, 1.0 / Math.sqrt(uMin));
                final double vLo = 1.0 / Math.sqrt(vMax);
                final double vHi = 1.0 / Math.sqrt(vMin);
                final double yScaleMin = Math.max(0.1, yScaleMinRaw);
                final double yScaleMax = Math.min(0.9, yScaleMaxRaw);

                if (hHi - hLo < 5e-4 || hHi - hLo > 2.0 || yScaleMax - yScaleMin < 5e-4) {
                    continue;
                }
                if (hLo > hHi || yScaleMin > yScaleMax) {
                    continue;
                }

                // floor level satisfies yd(boty - 1) <= floor < yd(boty) where yd = (wy - 0.5 - cy) / vr
                final double topFloorNum = (botY - centerY) - 0.5;
                final double floorHi = Math.min(-0.4, Math.max(topFloorNum / vLo, topFloorNum / vHi));

                final double botFloorNum = (botY - 1 - centerY) - 0.5;
                final double floorLo = (0.5 / (hLo * hLo) + (botFloorNum / vLo) * (botFloorNum / vLo) < 1.0)
                        ? Math.max(-1.0, Math.min(botFloorNum / vLo, botFloorNum / vHi))
                        : -1.0;
                if (floorLo > floorHi) {
                    continue;
                }

                final double hMid = 0.5 * (hLo + hHi);
                final double vMid = 0.5 * (vLo + vHi);
                final double floorMid = 0.5 * (floorLo + floorHi);

                final double voxelAgreement = scoreEllipsoidFit(grid, x, centerY, z, hMid, vMid, floorMid);
                if (voxelAgreement < 0.80) {
                    continue;
                }

                final double combinedScore = voxelAgreement * 0.75 + symmetry * 0.25 + (threshold == 0.75 ? 0.02 : 0.0);
                if (combinedScore > bestScore) {
                    bestScore = combinedScore;
                    final List<TunnelPortal> portals = extractTunnelPortals(grid, x, centerY, z, hMid, vMid, floorMid);
                    bestFit = new FittedRoom(
                            x, centerY, z, x >> 4, z >> 4,
                            hLo, hHi, vLo, vHi, yScaleMin, yScaleMax, floorLo, floorHi,
                            voxelAgreement, ringsUsed, portals);
                }

                // strict threshold worked for this center y so skip the looser pass
                break;
            }
        }

        return bestFit;
    }

    private static List<TunnelPortal> extractTunnelPortals(final OpenGrid grid, final int x, final int y, final int z,
                                                           final double radiusH, final double radiusV, final double floorLevel) {
        final int maxHoriz = (int) Math.ceil(radiusH * 1.40) + 2;
        final int maxVert = (int) Math.ceil(radiusV * 1.45) + 3;
        final Set<Long> shellOpen = new HashSet<>();

        // collect open voxels in a thin shell e2 in [1.0 1.85] just outside the room wall
        for (int offX = -maxHoriz; offX <= maxHoriz + 1; offX++) {
            final double xd = (offX - 0.5) / radiusH;

            for (int offZ = -maxHoriz; offZ <= maxHoriz; offZ++) {
                final double zd = (offZ + 0.5) / radiusH;
                final double horizSq = xd * xd + zd * zd;
                if (horizSq > 1.95) {
                    continue;
                }

                for (int offY = -maxVert; offY <= maxVert + 1; offY++) {
                    final double yd = (offY - 0.5) / radiusV;
                    final double ellipSq = horizSq + yd * yd;
                    if (ellipSq < 1.0 || ellipSq > 1.85 || yd < floorLevel - 0.6) {
                        continue;
                    }

                    if (grid.get(x + offX, y + offY, z + offZ) == 1) {
                        shellOpen.add(packOffset(offX, offY, offZ));
                    }
                }
            }
        }

        final List<TunnelPortal> portals = new ArrayList<>();
        final Set<Long> visited = new HashSet<>();
        final ArrayDeque<Long> queue = new ArrayDeque<>();
        final List<double[]> componentVoxels = new ArrayList<>();

        for (final long startKey : shellOpen) {
            if (!visited.add(startKey)) {
                continue;
            }

            queue.clear();
            queue.add(startKey);
            componentVoxels.clear();
            int count = 0;

            while (!queue.isEmpty()) {
                final long packed = queue.poll();
                final int offX = unpackX(packed);
                final int offY = unpackY(packed);
                final int offZ = unpackZ(packed);

                final double xd = (offX - 0.5) / radiusH;
                final double yd = (offY - 0.5) / radiusV;
                final double zd = (offZ + 0.5) / radiusH;
                final double ellipSq = xd * xd + yd * yd + zd * zd;

                componentVoxels.add(new double[]{offX + 0.5, offY - 0.5, offZ + 0.5, ellipSq});
                count++;

                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) {
                                continue;
                            }

                            final long neighbor = packOffset(offX + dx, offY + dy, offZ + dz);
                            if (shellOpen.contains(neighbor) && visited.add(neighbor)) {
                                queue.add(neighbor);
                            }
                        }
                    }
                }
            }

            if (count >= 5 && count <= 2500) {
                // weight innermost wall exit voxels heavily by 1 / (e2 - 0.85) so tunnel curvature drifts less
                componentVoxels.sort(Comparator.comparingDouble(v -> v[3]));

                int innerCount = 0;
                while (innerCount < componentVoxels.size() && componentVoxels.get(innerCount)[3] <= 1.35) {
                    innerCount++;
                }
                final int useCount = (innerCount >= 4) ? Math.min(innerCount, 36) : Math.min(componentVoxels.size(), 20);

                double sumX = 0, sumY = 0, sumZ = 0, sumWeight = 0;
                for (int i = 0; i < useCount; i++) {
                    final double[] voxel = componentVoxels.get(i);
                    final double weight = 1.0 / (voxel[3] - 0.85);
                    sumX += voxel[0] * weight;
                    sumY += voxel[1] * weight;
                    sumZ += voxel[2] * weight;
                    sumWeight += weight;
                }

                final double dirX = sumX / sumWeight;
                final double dirY = sumY / sumWeight;
                final double dirZ = sumZ / sumWeight;
                final double horizDist = Math.hypot(dirX, dirZ);

                if (horizDist >= 1.5) {
                    final double rawYaw = Math.atan2(dirZ, dirX);
                    final double yaw = (rawYaw < 0) ? rawYaw + Math.PI * 2.0 : rawYaw;
                    final double pitch = Math.atan2(dirY, horizDist);
                    portals.add(new TunnelPortal((float) yaw, (float) pitch, count));
                }
            }
        }

        // prefer clean tunnel sized holes over giant noise cave breaches
        portals.sort(Comparator.comparingInt(p -> Math.abs(p.voxelCount - 35)));
        return portals;
    }

    private static long packOffset(final int offX, final int offY, final int offZ) {
        return (((long) (offX + 512)) << 22) | (((long) (offY + 512)) << 11) | (offZ + 512);
    }

    private static int unpackX(final long key) { return (int) ((key >>> 22) & 0x7FFL) - 512; }
    private static int unpackY(final long key) { return (int) ((key >>> 11) & 0x7FFL) - 512; }
    private static int unpackZ(final long key) { return (int) (key & 0x7FFL) - 512; }

    private static double scoreEllipsoidFit(final OpenGrid grid, final int x, final int y, final int z,
                                            final double radiusH, final double radiusV, final double floorLevel) {
        final int maxHoriz = (int) Math.ceil(radiusH) + 1;
        final int maxVert = (int) Math.ceil(radiusV) + 1;
        int insideTotal = 0, insideMatch = 0;
        int outsideTotal = 0, outsideMatch = 0;

        for (int offX = -maxHoriz; offX <= maxHoriz + 1; offX++) {
            final double xd = (offX - 0.5) / radiusH;

            for (int offZ = -maxHoriz; offZ <= maxHoriz; offZ++) {
                final double zd = (offZ + 0.5) / radiusH;
                final double horizSq = xd * xd + zd * zd;
                if (horizSq > 1.7) {
                    continue;
                }

                for (int offY = -maxVert; offY <= maxVert + 1; offY++) {
                    final double yd = (offY - 0.5) / radiusV;
                    final byte cell = grid.get(x + offX, y + offY, z + offZ);
                    if (cell < 0) {
                        continue;
                    }

                    final boolean inside = (yd > floorLevel) && (horizSq + yd * yd < 1.0);
                    if (inside) {
                        insideTotal++;
                        if (cell == 1) insideMatch++;
                    } else if (yd > floorLevel && horizSq + yd * yd < 1.55) {
                        outsideTotal++;
                        if (cell == 0) outsideMatch++;
                    }
                }
            }
        }

        if (insideTotal < 30 || outsideTotal < 30) {
            return 0.0;
        }

        return 0.5 * ((double) insideMatch / insideTotal) + 0.5 * ((double) outsideMatch / outsideTotal);
    }

    // sutherland hodgman clip of a 2d convex polygon against a*x + b*y <= c
    private static List<double[]> clipPolygon(final List<double[]> poly, final double a, final double b, final double c) {
        final int count = poly.size();
        if (count == 0) {
            return poly;
        }

        final List<double[]> clipped = new ArrayList<>(count + 1);
        for (int i = 0; i < count; i++) {
            final double[] p1 = poly.get(i);
            final double[] p2 = poly.get((i + 1) % count);
            final double dist1 = a * p1[0] + b * p1[1] - c;
            final double dist2 = a * p2[0] + b * p2[1] - c;

            if (dist1 <= 1e-12) {
                clipped.add(p1);
            }

            if ((dist1 < -1e-12 && dist2 > 1e-12) || (dist1 > 1e-12 && dist2 < -1e-12)) {
                final double t = dist1 / (dist1 - dist2);
                clipped.add(new double[]{p1[0] + t * (p2[0] - p1[0]), p1[1] + t * (p2[1] - p1[1])});
            }
        }

        return clipped;
    }
}
