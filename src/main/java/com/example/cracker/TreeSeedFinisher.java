package com.example.cracker;

//? if <26.3 {
/*import com.example.mixin.CountPlacementAccessor;*/
//?}
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
//? if >=1.19.3 {
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
//?} else {
/*import net.minecraft.data.BuiltinRegistries;*/
//?}
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
//? if >=1.19.4 {
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
//?}
//? if >=1.19 {
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.BitRandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.BiomeSource;*/
//?}
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
//? if <1.19 {
/*import java.util.Random;*/
//?}

public final class TreeSeedFinisher {
    private static final int VEG_STEP = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
    private static volatile Map<ResourceKey<Biome>, TreeSpec> biomeTreeSpecs;

    public record TreeSpec(int globalIndex, IntProvider countProvider, boolean isConstantCount, int constantCount) {}

    public record ChunkTreeObs(int chunkX, int chunkZ, TreeSpec spec, long mask0, long mask1, long mask2, long mask3, int treeCount) {
        boolean hasTree(final int localX, final int localZ) {
            final int bit = (localX << 4) | localZ;
            return switch (bit >>> 6) {
                case 0 -> ((mask0 >>> (bit & 63)) & 1L) != 0L;
                case 1 -> ((mask1 >>> (bit & 63)) & 1L) != 0L;
                case 2 -> ((mask2 >>> (bit & 63)) & 1L) != 0L;
                default -> ((mask3 >>> (bit & 63)) & 1L) != 0L;
            };
        }
    }

    public record TreeFinishResult(OptionalLong seed64, int bestHits, int secondBestHits, int chunksUsed, long elapsedMs) {}

    private TreeSeedFinisher() {}

    private static IntProvider countProviderOf(final CountPlacement placement) {
        //? if >=26.3 {
        return placement.count();
        //?} else {
        /*return ((CountPlacementAccessor) placement).seedcrack$getCount();*/
        //?}
    }

    private static int minValueOf(final IntProvider provider) {
        //? if >=26.1 {
        return provider.minInclusive();
        //?} else {
        /*return provider.getMinValue();*/
        //?}
    }

    private static int constantValueOf(final ConstantInt provider) {
        //? if >=26.1 {
        return provider.value();
        //?} else {
        /*return provider.getValue();*/
        //?}
    }

    private static boolean isMangroveRoots(final BlockState state) {
        //? if >=1.19 {
        return state.is(Blocks.MUDDY_MANGROVE_ROOTS);
        //?} else {
        /*return false;*/
        //?}
    }

    //? if >=1.19.3 {
    private static HolderLookup.Provider vanillaLookup() {
        //? if >=26.3 {
        return VanillaRegistries.createWorldLookup();
        //?} else {
        /*return VanillaRegistries.createLookup();*/
        //?}
    }
    //?}

    public static Map<ResourceKey<Biome>, TreeSpec> getBiomeTreeSpecs() {
        final Map<ResourceKey<Biome>, TreeSpec> cached = biomeTreeSpecs;
        if (cached != null) {
            return cached;
        }

        synchronized (TreeSeedFinisher.class) {
            if (biomeTreeSpecs != null) {
                return biomeTreeSpecs;
            }

            //? if >=1.19.4 {
            final HolderLookup.Provider vanilla = vanillaLookup();
            final Holder<MultiNoiseBiomeSourceParameterList> params = vanilla
                    .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                    .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
            final MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(params);

            final List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
                    List.copyOf(biomeSource.possibleBiomes()),
                    biome -> biome.value().getGenerationSettings().features(),
                    true);
            final FeatureSorter.StepFeatureData vegStepData = steps.get(VEG_STEP);

            final HolderLookup.RegistryLookup<PlacedFeature> placedReg = vanilla.lookupOrThrow(Registries.PLACED_FEATURE);
            final Map<PlacedFeature, String> placedNames = new HashMap<>();
            placedReg.listElements().forEach(ref -> placedNames.put(ref.value(), VersionCompat.keyPath(ref.key())));
            //?} else if >=1.19.3 {
            /*final HolderLookup.Provider vanilla = vanillaLookup();
            final MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.Preset.OVERWORLD.biomeSource(
                    vanilla.lookupOrThrow(Registries.BIOME));

            final List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
                    List.copyOf(biomeSource.possibleBiomes()),
                    biome -> biome.value().getGenerationSettings().features(),
                    true);
            final FeatureSorter.StepFeatureData vegStepData = steps.get(VEG_STEP);

            final HolderLookup.RegistryLookup<PlacedFeature> placedReg = vanilla.lookupOrThrow(Registries.PLACED_FEATURE);
            final Map<PlacedFeature, String> placedNames = new HashMap<>();
            placedReg.listElements().forEach(ref -> placedNames.put(ref.value(), VersionCompat.keyPath(ref.key())));*/
            //?} else if >=1.19 {
            /*final MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.Preset.OVERWORLD.biomeSource(BuiltinRegistries.BIOME);
            final List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
                    List.copyOf(biomeSource.possibleBiomes()),
                    biome -> biome.value().getGenerationSettings().features(),
                    true);
            final FeatureSorter.StepFeatureData vegStepData = steps.get(VEG_STEP);

            final Map<PlacedFeature, String> placedNames = new HashMap<>();
            for (final Map.Entry<ResourceKey<PlacedFeature>, PlacedFeature> entry : BuiltinRegistries.PLACED_FEATURE.entrySet()) {
                placedNames.put(entry.getValue(), VersionCompat.keyPath(entry.getKey()));
            }*/
            //?} else {
            /*final MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.Preset.OVERWORLD.biomeSource(BuiltinRegistries.BIOME);
            final List<BiomeSource.StepFeatureData> steps = biomeSource.featuresPerStep();
            final BiomeSource.StepFeatureData vegStepData = steps.get(VEG_STEP);*/
            //?}

            final Map<ResourceKey<Biome>, TreeSpec> specsByBiome = new HashMap<>();

            for (final Holder<Biome> biomeHolder : biomeSource.possibleBiomes()) {
                final Optional<ResourceKey<Biome>> keyOpt = biomeHolder.unwrapKey();
                if (keyOpt.isEmpty()) {
                    continue;
                }

                final List<HolderSet<PlacedFeature>> features = biomeHolder.value().getGenerationSettings().features();
                if (VEG_STEP >= features.size()) {
                    continue;
                }

                for (final Holder<PlacedFeature> featureHolder : features.get(VEG_STEP)) {
                    final PlacedFeature feature = featureHolder.value();
                    //? if >=1.19 {
                    final String name = placedNames.getOrDefault(feature, "");
                    //?} else {
                    /*final ResourceLocation loc = BuiltinRegistries.PLACED_FEATURE.getKey(feature);
                    final String name = (loc != null) ? loc.getPath() : "";*/
                    //?}

                    if (!isTreePlacementName(name)) {
                        continue;
                    }

                    final List<PlacementModifier> modifiers = feature.placement();
                    if (modifiers.size() < 2) {
                        continue;
                    }
                    if (!(modifiers.get(0) instanceof final CountPlacement countMod)) {
                        continue;
                    }
                    if (!(modifiers.get(1) instanceof InSquarePlacement)) {
                        continue;
                    }

                    // only track biomes where at least one tree placement attempt always runs
                    final IntProvider countProvider = countProviderOf(countMod);
                    if (minValueOf(countProvider) < 1) {
                        continue;
                    }

                    final int globalIndex = vegStepData.indexMapping().applyAsInt(feature);
                    if (globalIndex < 0) {
                        continue;
                    }

                    final boolean isConst = countProvider instanceof ConstantInt;
                    final int constVal = isConst ? constantValueOf((ConstantInt) countProvider) : 0;
                    specsByBiome.put(keyOpt.get(), new TreeSpec(globalIndex, countProvider, isConst, constVal));
                    break;
                }
            }

            biomeTreeSpecs = specsByBiome;
            return specsByBiome;
        }
    }

    private static boolean isTreePlacementName(final String name) {
        return name.startsWith("trees_")
                || name.equals("dark_forest_vegetation")
                || name.equals("pale_garden_vegetation")
                || name.equals("birch_tall")
                || name.equals("bamboo_vegetation");
    }

    public static List<ChunkTreeObs> collectObservations(final Level level, final ChunkPos center, final int radius) {
        final Map<ResourceKey<Biome>, TreeSpec> specs = getBiomeTreeSpecs();
        final List<ChunkTreeObs> observations = new ArrayList<>();
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dcx = -radius; dcx <= radius; dcx++) {
            for (int dcz = -radius; dcz <= radius; dcz++) {
                final int chunkX = VersionCompat.chunkX(center) + dcx;
                final int chunkZ = VersionCompat.chunkZ(center) + dcz;
                final LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }

                final int midX = (chunkX << 4) + 8;
                final int midZ = (chunkZ << 4) + 8;
                final int midY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 8, 8);
                final Holder<Biome> centerBiome = level.getBiome(cursor.set(midX, midY, midZ));
                final ResourceKey<Biome> biomeKey = centerBiome.unwrapKey().orElse(null);
                if (biomeKey == null) {
                    continue;
                }

                final TreeSpec spec = specs.get(biomeKey);
                if (spec == null) {
                    continue;
                }

                // check corners match center biome so biome filter does not drop or shift the first tree
                boolean uniform = true;
                for (final int[] corner : new int[][]{{2, 2}, {2, 13}, {13, 2}, {13, 13}}) {
                    final int cornerY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, corner[0], corner[1]);
                    final Holder<Biome> cornerBiome = level.getBiome(cursor.set((chunkX << 4) + corner[0], cornerY, (chunkZ << 4) + corner[1]));
                    if (!cornerBiome.is(biomeKey)) {
                        uniform = false;
                        break;
                    }
                }
                if (!uniform) {
                    continue;
                }

                long mask0 = 0, mask1 = 0, mask2 = 0, mask3 = 0;
                int treeCount = 0;

                for (int localX = 0; localX < 16; localX++) {
                    for (int localZ = 0; localZ < 16; localZ++) {
                        final int worldX = (chunkX << 4) + localX;
                        final int worldZ = (chunkZ << 4) + localZ;
                        final int topY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ);
                        if (topY < 50) {
                            continue;
                        }

                        final BlockState topState = chunk.getBlockState(cursor.set(worldX, topY, worldZ));
                        if (!topState.is(BlockTags.LOGS)) {
                            continue;
                        }

                        int baseY = topY;
                        while (baseY > 40 && chunk.getBlockState(cursor.set(worldX, baseY - 1, worldZ)).is(BlockTags.LOGS)) {
                            baseY--;
                        }

                        final BlockState below = chunk.getBlockState(cursor.set(worldX, baseY - 1, worldZ));

                        // allow solid non wood ground too because paper anti xray mode 2 obfuscates dirt directly under logs
                        final boolean validGround = below.is(BlockTags.DIRT)
                                || isMangroveRoots(below)
                                || (!below.isAir()
                                        && below.getFluidState().isEmpty()
                                        && !below.is(BlockTags.PLANKS)
                                        && !below.is(BlockTags.LOGS)
                                        && !below.getCollisionShape(level, cursor).isEmpty());

                        if (validGround) {
                            final int bit = (localX << 4) | localZ;
                            switch (bit >>> 6) {
                                case 0 -> mask0 |= 1L << (bit & 63);
                                case 1 -> mask1 |= 1L << (bit & 63);
                                case 2 -> mask2 |= 1L << (bit & 63);
                                default -> mask3 |= 1L << (bit & 63);
                            }
                            treeCount++;
                        }
                    }
                }

                if (treeCount >= 2 && treeCount <= 48) {
                    observations.add(new ChunkTreeObs(chunkX, chunkZ, spec, mask0, mask1, mask2, mask3, treeCount));
                }
            }
        }

        // prefer sparser chunks near 8 trunks for lowest random hit probability per chunk
        observations.sort(Comparator.comparingInt(obs -> Math.abs(obs.treeCount() - 8)));
        return observations;
    }

    public static TreeFinishResult finish64(final long worldSeed48, final List<ChunkTreeObs> allObs) {
        final long startNs = System.nanoTime();
        final int chunkCount = Math.min(allObs.size(), 32);

        if (chunkCount < 4) {
            return new TreeFinishResult(OptionalLong.empty(), 0, 0, chunkCount, (System.nanoTime() - startNs) / 1_000_000L);
        }

        final ChunkTreeObs[] chunkObs = allObs.subList(0, chunkCount).toArray(new ChunkTreeObs[0]);
        final FastXoroshiro rng = new FastXoroshiro();

        int bestHits = -1;
        int secondHits = -1;
        long bestSeed = 0L;
        final int earlyPruneIdx = Math.min(8, chunkCount);
        final long base48 = worldSeed48 & LargeFeatureSeedInverter.MASK48;

        for (int upper16 = 0; upper16 < 65536; upper16++) {
            final long cand64 = (((long) upper16) << 48) | base48;
            int hits = 0;

            for (int i = 0; i < chunkCount; i++) {
                final ChunkTreeObs chunk = chunkObs[i];

                // set decoration seed computes (origin x * (next long | 1) + origin z * (next long | 1)) ^ world seed
                rng.setSeed64(cand64);
                final long xScale = rng.nextLong() | 1L;
                final long zScale = rng.nextLong() | 1L;
                final long decoSeed = ((long) (chunk.chunkX << 4) * xScale + (long) (chunk.chunkZ << 4) * zScale) ^ cand64;

                // set feature seed offsets deco seed by global index + 10000 * step index
                final long featureSeed = decoSeed + chunk.spec.globalIndex + 10000L * VEG_STEP;
                rng.setSeed64(featureSeed);

                final int count = chunk.spec.isConstantCount
                        ? chunk.spec.constantCount
                        : chunk.spec.countProvider.sample(rng);

                if (count > 0) {
                    final int localX = rng.nextInt(16);
                    final int localZ = rng.nextInt(16);
                    if (chunk.hasTree(localX, localZ)) {
                        hits++;
                    }
                }

                if (i == earlyPruneIdx - 1 && hits < 2 && bestHits >= 4) {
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

        // require strong hit count and margin so randomized paper feature seeds stay noise free
        final int minHits = Math.max(5, (chunkCount * 3) / 8);
        final int minMargin = Math.max(4, chunkCount / 7);
        final boolean confident = bestHits >= minHits && (bestHits - secondHits) >= minMargin;

        return new TreeFinishResult(
                confident ? OptionalLong.of(bestSeed) : OptionalLong.empty(),
                bestHits, secondHits, chunkCount, elapsedMs);
    }

    // inline xoroshiro128++ matching worldgen random wrapping xoroshiro random source
    //? if >=1.19 {
    private static final class FastXoroshiro implements BitRandomSource {
    //?} else {
    /*private static final class FastXoroshiro extends Random {*/
    //?}
        private long state0;
        private long state1;

        void setSeed64(final long seed) {
            final long lo = seed ^ 0x6A09E667F3BCC909L;
            final long hi = lo + -7046029254386353131L;
            this.state0 = mixStafford13(lo);
            this.state1 = mixStafford13(hi);

            if ((this.state0 | this.state1) == 0L) {
                this.state0 = -7046029254386353131L;
                this.state1 = 7640891576956012809L;
            }
        }

        private static long mixStafford13(long z) {
            z = (z ^ (z >>> 30)) * -4658895280553007687L;
            z = (z ^ (z >>> 27)) * -7723592293110705685L;
            return z ^ (z >>> 31);
        }

        private long rawNextLong() {
            final long a = this.state0;
            long b = this.state1;
            final long result = Long.rotateLeft(a + b, 17) + a;
            b ^= a;
            this.state0 = Long.rotateLeft(a, 49) ^ b ^ (b << 21);
            this.state1 = Long.rotateLeft(b, 28);
            return result;
        }

        //? if >=1.19 {
        @Override
        public int next(final int bits) {
            return (int) (rawNextLong() >>> (64 - bits));
        }

        @Override public RandomSource fork() { throw new UnsupportedOperationException(); }
        @Override public PositionalRandomFactory forkPositional() { throw new UnsupportedOperationException(); }
        @Override public void setSeed(final long seed) { setSeed64(seed); }
        @Override public double nextGaussian() { throw new UnsupportedOperationException(); }
        //?} else {
        /*@Override
        protected int next(final int bits) {
            return (int) (rawNextLong() >>> (64 - bits));
        }

        @Override
        public void setSeed(final long seed) {
            setSeed64(seed);
        }*/
        //?}
    }
}
