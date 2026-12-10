package com.modporter.runtime.forge1122.legacy;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldServerMulti;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;

/** Preserves legacy bounds and observes queued chunks without cancelling unload. */
public final class LegacyWorldDifficulty {
    private LegacyWorldDifficulty() {}

    public static DifficultyInstance at(String abi, World world, BlockPos position) {
        LegacyRuntimeAbi.requireWorldDifficulty(abi);

        if (world == null) throw new NullPointerException("world");
        Vec3i coords = position;
        int x = coords.getX();
        int z = coords.getZ();
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000
                || coords.getY() < 0 || coords.getY() >= 256) {
            return new DifficultyInstance(world.getDifficulty(), world.getWorldTime(), 0L, 0.0F);
        }
        if (world.isRemote) {

            return world.getDifficultyForLocation(position);
        }
        if (world.getClass() != WorldServer.class && world.getClass() != WorldServerMulti.class) {
            throw new IllegalArgumentException("No Forge 1.8.9 difficulty compatibility rule for this World implementation");
        }
        ChunkProviderServer provider = ((WorldServer) world).getChunkProvider();
        if (provider.getClass() != ChunkProviderServer.class) {
            throw new IllegalArgumentException("No Forge 1.8.9 difficulty compatibility rule for this chunk provider");
        }
        int cx = x >> 4;
        int cz = z >> 4;
        long inhabited = 0L;
        float moon = 0.0F;
        if (provider.chunkExists(cx, cz)) {
            moon = world.getCurrentMoonPhaseFactor();

            Chunk result = null;
            for (Chunk chunk : provider.getLoadedChunks()) {
                if (chunk.x == cx && chunk.z == cz) {
                    result = chunk;
                    break;
                }
            }
            if (result == null) {
                throw new IllegalStateException("Loaded native chunk map has no matching coordinates");
            }
            inhabited = result.getInhabitedTime();
        }
        return new DifficultyInstance(world.getDifficulty(), world.getWorldTime(), inhabited, moon);
    }
}
