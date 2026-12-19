package com.example.cracker;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;

public final class VersionCompat {
    private VersionCompat() {}

    public static int chunkX(final ChunkPos pos) {
        //? if >=26.1 {
        return pos.x();
        //?} else {
        /*return pos.x;*/
        //?}
    }

    public static int chunkZ(final ChunkPos pos) {
        //? if >=26.1 {
        return pos.z();
        //?} else {
        /*return pos.z;*/
        //?}
    }

    public static ChunkPos chunkPos(final BlockPos pos) {
        //? if >=26.1 {
        return ChunkPos.containing(pos);
        //?} else {
        /*return new ChunkPos(pos);*/
        //?}
    }

    public static String keyPath(final ResourceKey<?> key) {
        //? if >=1.21.11 {
        return key.identifier().getPath();
        //?} else {
        /*return key.location().getPath();*/
        //?}
    }
}
