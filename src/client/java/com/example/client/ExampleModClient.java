package com.example.client;

import com.example.ExampleMod;
import com.example.cracker.CarverCracker;
import com.example.cracker.DeepslateSeedFinisher;
import com.example.cracker.RoomScanner;
import com.example.cracker.TreeSeedFinisher;
import com.example.cracker.VersionCompat;
import com.example.mixin.BiomeManagerAccessor;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
//? if >=26.1 {
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
//?} else if >=1.19 {
/*import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;*/
//?} else {
/*import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.minecraft.network.chat.TextComponent;*/
//?}
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ExampleModClient implements ClientModInitializer {
    private static final int AUTO_MIN_RADIUS = 5;
    private static final int AUTO_MAX_RADIUS = 8;

    private enum Stage4Mode { AUTO, TREES_ONLY, DEEPSLATE_ONLY }

    private volatile boolean autoAttemptedThisWorld = false;
    private volatile boolean running = false;
    private volatile AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private int tickCounter = 0;
    private int lastAutoChunkCount = 0;
    private int stableAutoChecks = 0;
    private int readyAutoChecks = 0;

    @Override
    public void onInitializeClient() {
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            resetAutoState();

            // warm up vanilla feature indices off the render thread while spawn chunks stream in
            final Thread warmup = new Thread(TreeSeedFinisher::getBiomeTreeSpecs, "seedcrack-warmup");
            warmup.setDaemon(true);
            warmup.start();
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> resetAutoState());

        // wait for initial overworld chunks to finish streaming in before triggering auto crack
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (autoAttemptedThisWorld || running) {
                return;
            }
            if (++tickCounter % 10 != 0) {
                return;
            }

            final ClientLevel level = client.level;
            if (level == null || client.player == null || !level.dimension().equals(Level.OVERWORLD)) {
                return;
            }

            final ChunkPos center = VersionCompat.chunkPos(client.player.blockPosition());
            final int loadedRadius = detectLoadedRadius(level, center, AUTO_MAX_RADIUS);
            final int loadedCount = level.getChunkSource().getLoadedChunksCount();

            if (loadedRadius >= AUTO_MIN_RADIUS) {
                readyAutoChecks++;
                if (loadedCount > lastAutoChunkCount) {
                    lastAutoChunkCount = loadedCount;
                    stableAutoChecks = 0;
                    if (readyAutoChecks < 6) {
                        return;
                    }
                } else {
                    stableAutoChecks++;
                }

                if (stableAutoChecks >= 2 || readyAutoChecks >= 6) {
                    autoAttemptedThisWorld = true;
                    startCrack(client, loadedRadius, Stage4Mode.AUTO);
                }
            } else {
                lastAutoChunkCount = loadedCount;
                stableAutoChecks = 0;
                readyAutoChecks = 0;
            }
        });

        registerClientCommands();
    }

    private void resetAutoState() {
        cancelActive();
        autoAttemptedThisWorld = false;
        tickCounter = 0;
        lastAutoChunkCount = 0;
        stableAutoChecks = 0;
        readyAutoChecks = 0;
    }

    private void registerClientCommands() {
        //? if >=26.1 {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommands.literal("seedcrack")
                    .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.AUTO))
                    .then(ClientCommands.argument("radius", IntegerArgumentType.integer(4, 12))
                            .executes(ctx -> {
                                startCrack(ctx.getSource().getClient(), IntegerArgumentType.getInteger(ctx, "radius"), Stage4Mode.AUTO);
                                return 1;
                            }))
                    .then(ClientCommands.literal("trees")
                            .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.TREES_ONLY)))
                    .then(ClientCommands.literal("deepslate")
                            .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.DEEPSLATE_ONLY)))
                    .then(ClientCommands.literal("cancel")
                            .executes(ctx -> runCancelCommand(ctx.getSource().getClient()))));
        });
        //?} else if >=1.19 {
        /*ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("seedcrack")
                    .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.AUTO))
                    .then(ClientCommandManager.argument("radius", IntegerArgumentType.integer(4, 12))
                            .executes(ctx -> {
                                startCrack(ctx.getSource().getClient(), IntegerArgumentType.getInteger(ctx, "radius"), Stage4Mode.AUTO);
                                return 1;
                            }))
                    .then(ClientCommandManager.literal("trees")
                            .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.TREES_ONLY)))
                    .then(ClientCommandManager.literal("deepslate")
                            .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.DEEPSLATE_ONLY)))
                    .then(ClientCommandManager.literal("cancel")
                            .executes(ctx -> runCancelCommand(ctx.getSource().getClient()))));
        });*/
        //?} else {
        /*ClientCommandManager.DISPATCHER.register(ClientCommandManager.literal("seedcrack")
                .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.AUTO))
                .then(ClientCommandManager.argument("radius", IntegerArgumentType.integer(4, 12))
                        .executes(ctx -> {
                            startCrack(ctx.getSource().getClient(), IntegerArgumentType.getInteger(ctx, "radius"), Stage4Mode.AUTO);
                            return 1;
                        }))
                .then(ClientCommandManager.literal("trees")
                        .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.TREES_ONLY)))
                .then(ClientCommandManager.literal("deepslate")
                        .executes(ctx -> runAutoCommand(ctx.getSource().getClient(), Stage4Mode.DEEPSLATE_ONLY)))
                .then(ClientCommandManager.literal("cancel")
                        .executes(ctx -> runCancelCommand(ctx.getSource().getClient()))));*/
        //?}
    }

    private int runAutoCommand(final Minecraft client, final Stage4Mode mode) {
        final ClientLevel level = client.level;
        if (level == null || client.player == null) {
            return 0;
        }

        final ChunkPos center = VersionCompat.chunkPos(client.player.blockPosition());
        final int radius = Math.max(4, detectLoadedRadius(level, center, 8));
        startCrack(client, radius, mode);
        return 1;
    }

    private int runCancelCommand(final Minecraft client) {
        cancelActive();
        sendChat(client, text("[SeedCrack] Cancelled active search.").withStyle(ChatFormatting.YELLOW));
        return 1;
    }

    private void cancelActive() {
        cancelFlag.set(true);
        running = false;
    }

    // find largest square radius where at least 80 percent of chunks are genuinely loaded
    private static int detectLoadedRadius(final ClientLevel level, final ChunkPos center, final int maxRadius) {
        int bestRadius = 0;

        for (int radius = 4; radius <= maxRadius; radius++) {
            final int totalChunks = (2 * radius + 1) * (2 * radius + 1);
            int loadedChunks = 0;

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (level.getChunkSource().getChunkNow(VersionCompat.chunkX(center) + dx, VersionCompat.chunkZ(center) + dz) != null) {
                        loadedChunks++;
                    }
                }
            }

            if (loadedChunks * 10 >= totalChunks * 8) {
                bestRadius = radius;
            } else {
                break;
            }
        }

        return bestRadius;
    }

    private void startCrack(final Minecraft client, final int radius, final Stage4Mode mode) {
        final ClientLevel level = client.level;
        if (level == null || client.player == null) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            sendChat(client, text("[SeedCrack] Overworld only.").withStyle(ChatFormatting.RED));
            return;
        }
        if (running) {
            sendChat(client, text("[SeedCrack] Already running (/seedcrack cancel to stop).").withStyle(ChatFormatting.YELLOW));
            return;
        }

        cancelFlag = new AtomicBoolean(false);
        final AtomicBoolean myCancel = cancelFlag;
        running = true;

        final ChunkPos center = VersionCompat.chunkPos(client.player.blockPosition());
        final long biomeZoomSeed = ((BiomeManagerAccessor) level.getBiomeManager()).seedcrack$getBiomeZoomSeed();
        final OptionalLong hashedSeedOpt = (mode == Stage4Mode.AUTO) ? OptionalLong.of(biomeZoomSeed) : OptionalLong.empty();

        // snapshot terrain deepslate and trees on the client thread so worker threads stay off client level
        final long snapStartNs = System.nanoTime();
        final RoomScanner.OpenGrid grid = new RoomScanner.OpenGrid(level, center, radius);
        final List<DeepslateSeedFinisher.DeepslateObs> deepslateObs = DeepslateSeedFinisher.collectObservations(level, center, radius);
        final List<TreeSeedFinisher.ChunkTreeObs> treeObs = TreeSeedFinisher.collectObservations(level, center, radius);
        final long snapMs = (System.nanoTime() - snapStartNs) / 1_000_000L;

        sendChat(client, text(String.format(
                "[SeedCrack] Scanning radius %d (%d chunks loaded, %d deepslate, %d forested, snapshot %dms)...",
                radius, grid.loadedChunks, deepslateObs.size(), treeObs.size(), snapMs)).withStyle(ChatFormatting.GRAY));
        ExampleMod.LOGGER.info("[SeedCrack] Start center=({},{}) radius={} loadedChunks={} deepslate={} forested={} snap={}ms mode={}",
                VersionCompat.chunkX(center), VersionCompat.chunkZ(center), radius, grid.loadedChunks, deepslateObs.size(), treeObs.size(), snapMs, mode);

        final Thread worker = new Thread(() -> {
            try {
                final List<RoomScanner.FittedRoom> rooms = RoomScanner.scan(grid, center, radius);
                if (myCancel.get()) {
                    return;
                }

                ExampleMod.LOGGER.info("[SeedCrack] Detected {} candidate rooms (top {}):",
                        rooms.size(), Math.min(rooms.size(), 8));
                for (int i = 0; i < Math.min(rooms.size(), 8); i++) {
                    final RoomScanner.FittedRoom room = rooms.get(i);
                    ExampleMod.LOGGER.info("  [ROOM #{}] pos=({},{},{}) H=[{},{}] yS=[{},{}] score={} rings={} portals={}",
                            i, room.x(), room.y(), room.z(),
                            String.format("%.2f", room.hLo()), String.format("%.2f", room.hHi()),
                            String.format("%.2f", room.yScaleLo()), String.format("%.2f", room.yScaleHi()),
                            String.format("%.3f", room.score()), room.ringsUsed(), room.portals().size());
                }

                if (rooms.isEmpty()) {
                    sendChat(client, text("[SeedCrack] No carver rooms detected in loaded chunks; try walking a few chunks and running /seedcrack.")
                            .withStyle(ChatFormatting.RED));
                    return;
                }

                final CarverCracker.CrackResult crackResult = CarverCracker.crack(
                        grid, center, radius, rooms, hashedSeedOpt, myCancel::get, ExampleMod.LOGGER::info);
                if (myCancel.get()) {
                    return;
                }
                if (crackResult == null) {
                    sendChat(client, text(String.format(
                            "[SeedCrack] No seed match from %d room candidates (radius %d). Walk ~3-4 chunks and run /seedcrack.",
                            rooms.size(), radius)).withStyle(ChatFormatting.RED));
                    return;
                }

                final OptionalLong hash64 = (mode == Stage4Mode.AUTO) ? crackResult.worldSeed64() : OptionalLong.empty();
                final DeepslateSeedFinisher.DeepslateFinishResult deepslateRes = (mode == Stage4Mode.TREES_ONLY)
                        ? new DeepslateSeedFinisher.DeepslateFinishResult(OptionalLong.empty(), 0, 0, 0, 0)
                        : DeepslateSeedFinisher.finish64(crackResult.worldSeed48(), deepslateObs);
                final TreeSeedFinisher.TreeFinishResult treeRes = (mode == Stage4Mode.DEEPSLATE_ONLY)
                        ? new TreeSeedFinisher.TreeFinishResult(OptionalLong.empty(), 0, 0, 0, 0)
                        : TreeSeedFinisher.finish64(crackResult.worldSeed48(), treeObs);

                final OptionalLong deepslate64 = deepslateRes.seed64();
                final OptionalLong tree64 = treeRes.seed64();
                final OptionalLong final64 = hash64.isPresent() ? hash64 : (deepslate64.isPresent() ? deepslate64 : tree64);

                final String verifyTag = buildVerifyTag(final64, hash64, deepslate64, tree64, deepslateRes, treeRes);

                if (final64.isPresent()) {
                    final String seedStr = Long.toString(final64.getAsLong());
                    final Component seedLink = text(seedStr).withStyle(copySeedStyle(seedStr));
                    final Component msg = text("[SeedCrack] Seed: ").withStyle(ChatFormatting.GOLD)
                            .append(seedLink)
                            .append(text(String.format(
                                    " [%s | carvers %.1f%% (%d vox) | %dms]",
                                    verifyTag, crackResult.crossChunkScore() * 100.0, crackResult.crossChunkVoxels(), crackResult.elapsedMs()))
                                    .withStyle(ChatFormatting.GRAY));
                    sendChat(client, msg);
                } else {
                    final String seed48Str = Long.toString(crackResult.worldSeed48());
                    sendChat(client, text(String.format(
                            "[SeedCrack] 48-bit structure seed: %s (%s | carvers %.1f%% | %dms)",
                            seed48Str, verifyTag, crackResult.crossChunkScore() * 100.0, crackResult.elapsedMs()))
                            .withStyle(ChatFormatting.AQUA));
                }
            } catch (final Exception e) {
                ExampleMod.LOGGER.error("[SeedCrack] Error during crack", e);
                sendChat(client, text("[SeedCrack] Error: " + e.getMessage()).withStyle(ChatFormatting.RED));
            } finally {
                running = false;
            }
        }, "seedcrack-main");

        worker.setDaemon(true);
        worker.start();
    }

    private static String buildVerifyTag(final OptionalLong final64, final OptionalLong hash64,
                                         final OptionalLong deepslate64, final OptionalLong tree64,
                                         final DeepslateSeedFinisher.DeepslateFinishResult deepslateRes,
                                         final TreeSeedFinisher.TreeFinishResult treeRes) {
        if (final64.isEmpty()) {
            return "48-bit only (Stage 4 inconclusive)";
        }

        final long seed = final64.getAsLong();
        final StringBuilder tag = new StringBuilder();

        if (hash64.isPresent() && hash64.getAsLong() == seed) {
            tag.append("hashedSeed");
        }
        if (deepslate64.isPresent() && deepslate64.getAsLong() == seed) {
            if (!tag.isEmpty()) tag.append(" + ");
            tag.append(String.format("deepslate (%d/%d, %dms)", deepslateRes.bestHits(), deepslateRes.samplesUsed(), deepslateRes.elapsedMs()));
        }
        if (tree64.isPresent() && tree64.getAsLong() == seed) {
            if (!tag.isEmpty()) tag.append(" + ");
            tag.append(String.format("trees (%d/%d, %dms)", treeRes.bestHits(), treeRes.chunksUsed(), treeRes.elapsedMs()));
        }

        return tag.toString();
    }

    private static MutableComponent text(final String s) {
        //? if >=1.19 {
        return Component.literal(s);
        //?} else {
        /*return new TextComponent(s);*/
        //?}
    }

    private static Style copySeedStyle(final String seedStr) {
        final Style base = Style.EMPTY.withColor(ChatFormatting.GREEN).withUnderlined(true);
        //? if >=1.21.5 {
        return base
                .withClickEvent(new ClickEvent.CopyToClipboard(seedStr))
                .withHoverEvent(new HoverEvent.ShowText(text("Click to copy seed")));
        //?} else {
        /*return base
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, seedStr))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, text("Click to copy seed")));*/
        //?}
    }

    private static void sendChat(final Minecraft client, final Component msg) {
        client.execute(() -> {
            if (client.player != null) {
                //? if >=26.1 {
                client.player.sendSystemMessage(msg);
                //?} else {
                /*client.player.displayClientMessage(msg, false);*/
                //?}
            }
        });
    }
}
