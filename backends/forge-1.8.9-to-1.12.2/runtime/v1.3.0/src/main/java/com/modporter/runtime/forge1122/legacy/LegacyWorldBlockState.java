package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Method;
import java.util.Objects;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/** Source ABI for the stock inherited Forge World block read; not a ray tracer. */
public final class LegacyWorldBlockState {
    public static final String ABI = "forge1122-legacy-world-block-state/1";
    private static final Object ANCHOR = new Object();
    private static final ClassValue<Boolean> STOCK = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> worldType) {
            try {
                Method nativeRead;
                try { nativeRead = worldType.getMethod("func_180495_p", BlockPos.class); }
                catch (NoSuchMethodException named) { nativeRead = worldType.getMethod("getBlockState", BlockPos.class); }
                if (nativeRead.getDeclaringClass() != World.class) {
                    throw new LinkageError("MODPORTER_BLOCKREAD_DOMAIN_HOLD: unverified World.getBlockState override: "
                            + worldType.getName());
                }
                return Boolean.TRUE;
            } catch (ReflectiveOperationException | SecurityException wrong) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: missing Forge World block read binding", wrong);
            }
        }
    };

    private LegacyWorldBlockState() {}

    public static Object requireBlockRead(String requested) {
        if (!ABI.equals(requested))
            throw new LinkageError("MODPORTER_ABI_MISMATCH: block read requires " + requested + ", loaded capability is " + ABI);
        return ANCHOR;
    }

    static void verifyOwner(Class<? extends World> type) { STOCK.get(type); }

    public static IBlockState read(String requested, World world, BlockPos pos) {
        requireBlockRead(requested);
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(pos, "pos");
        verifyOwner(world.getClass());
        final int x=pos.getX(), z=pos.getZ(), y=pos.getY();
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 || y < 0 || y >= 256)
            return Blocks.AIR.getDefaultState();
        return world.getBlockState(pos);
    }
}
