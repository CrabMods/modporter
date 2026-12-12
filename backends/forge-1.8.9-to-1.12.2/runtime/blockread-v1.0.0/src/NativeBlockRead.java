package com.modporter.runtime.forge1122.blockread;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * Enter through the real virtual World slot, including extensions. Select the
 * old private validator only when that request reaches its original base body.
 * No reflected dispatch checks and no replacement, clone or tagging of a position.
 */
public final class NativeBlockRead {
    public static final String ABI = "forge1122-native-world-read/1";
    private static final ThreadLocal<Request> CURRENT = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE = new AtomicInteger();

    /** The loader adds this methodless interface only on an authenticated World. */
    public interface Installed {}

    private static final class Request {
        final World world;
        final BlockPos pos;
        boolean inside;
        Request(World world, BlockPos pos) { this.world = world; this.pos = pos; }

        boolean matches(World w, BlockPos p) { return !inside && w == world && p == pos; }
    }

    private NativeBlockRead() {}

    public static void require(String requested) {
        if (!ABI.equals(requested)) throw new LinkageError("MODPORTER_ABI_MISMATCH: block read");
    }

    public static IBlockState read(String requested, World world, BlockPos pos) {
        require(requested);
        if (world == null) throw new NullPointerException();
        if (!(world instanceof Installed)) throw new LinkageError("MODPORTER_BLOCKREAD_HOLD: missing World entry");
        Request outer = CURRENT.get();
        CURRENT.set(new Request(world, pos));
        ACTIVE.incrementAndGet();
        try {
            // Preserve null positions for overrides, and preserve invokevirtual (including super).
            return world.getBlockState(pos);
        } finally {
            ACTIVE.decrementAndGet();
            if (outer == null) CURRENT.remove();
            else CURRENT.set(outer);
        }
    }

    /** Fast path for ordinary native reads. The current thread alone owns its request. */
    public static boolean requested(World world, BlockPos pos) {
        if (ACTIVE.get() == 0) return false;
        Request r = CURRENT.get();
        return r != null && r.matches(world, pos);
    }

    /** Entry used only from the patched base implementation, never from a source rewrite. */
    public static IBlockState base(World world, BlockPos pos) {
        Request r = CURRENT.get();
        if (r == null || !r.matches(world, pos))
            throw new LinkageError("MODPORTER_BLOCKREAD_HOLD: no matching request");
        r.inside = true;
        try {
            // 2318 World.isValid is private. Its order and repeated virtual getters matter.
            if (pos.getX() < -30000000 || pos.getZ() < -30000000 ||
                pos.getX() >= 30000000 || pos.getZ() >= 30000000 ||
                pos.getY() < 0 || pos.getY() >= 256)
                return Blocks.AIR.getDefaultState();
            return world.getChunkFromBlockCoords(pos).getBlockState(pos);
        } finally {
            // Never arm lookups in the chunk itself. A second super call gets its own base visit.
            r.inside = false;
        }
    }
}
