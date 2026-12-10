package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Method;
import java.util.function.Function;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/** Explicit 1.8.9 ray compatibility for the verified narrow stock World call shape. */
public final class LegacyWorldRayTrace {
    public static final String ABI = "forge1122-legacy-world-ray/1";
    private static final Object ANCHOR = new Object();
    private static final ClassValue<Boolean> STOCK_RAY = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> world) {
            try {
                final Class<?>[] signature = {Vec3d.class, Vec3d.class, boolean.class, boolean.class, boolean.class};
                Method method;
                try { method = world.getMethod("func_147447_a", signature); }
                catch (NoSuchMethodException named) { method = world.getMethod("rayTraceBlocks", signature); }
                if (method.getDeclaringClass() != World.class || method.getReturnType() != RayTraceResult.class)
                    throw new LinkageError("MODPORTER_RAY_DOMAIN_HOLD: unverified World ray override");
                Method height;
                try { height = world.getMethod("func_175645_m", BlockPos.class); }
                catch (NoSuchMethodException named) { height = world.getMethod("getHeight", BlockPos.class); }
                return height.getDeclaringClass() == World.class && height.getReturnType() == BlockPos.class;
            } catch (ReflectiveOperationException | SecurityException missing) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: missing stock World ray slot", missing);
            }
        }
    };
    private LegacyWorldRayTrace() {}

    public static Object requireRay(String expected) {
        if (!ABI.equals(expected))
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy ray capability");
        return ANCHOR;
    }

    static void verifyOwner(Class<? extends World> type) {
        STOCK_RAY.get(type);
    }

    public static RayTraceResult trace(String abi, World world, Vec3d origin, Vec3d end,
                                       boolean liquids, boolean ignoreNull, boolean returnLast) {
        requireRay(abi);
        if (liquids || ignoreNull || !returnLast)
            throw new LinkageError("MODPORTER_RAY_DOMAIN_HOLD: only (false, false, true) was verified");
        verifyOwner(world.getClass());
        LegacyWorldBlockState.verifyOwner(world.getClass());
        return traceNarrow(world, pos -> LegacyWorldBlockState.read(LegacyWorldBlockState.ABI, world, pos),
                           origin, end, liquids, ignoreNull, returnLast);
    }
    private static final EnumFacing[] INCREASING = {EnumFacing.WEST, EnumFacing.DOWN, EnumFacing.NORTH};
    private static final EnumFacing[] DECREASING = {EnumFacing.EAST, EnumFacing.UP, EnumFacing.SOUTH};

    public static RayTraceResult traceThenStockHeight(String abi, World world, Vec3d origin, Vec3d end,
                                                      boolean liquids, boolean ignoreNull, boolean returnLast) {
        requireRay(abi);
        if (!STOCK_RAY.get(world.getClass()))
            throw new LinkageError("MODPORTER_RAY_DOMAIN_HOLD: unverified World getHeight override");
        return trace(abi, world, origin, end, liquids, ignoreNull, returnLast);
    }

    private static RayTraceResult traceNarrow(World world, Function<BlockPos,IBlockState> read,
                                Vec3d origin, Vec3d end, boolean liquids, boolean ignoreNull, boolean returnLast) {
        if (hasNaN(origin) || hasNaN(end)) return null;
        final int[] goal = cell(end);
        Vec3d point = origin;
        int[] voxel = cell(point);
        BlockPos pos = position(voxel);
        IBlockState state = read.apply(pos);
        Block block = state.getBlock();
        if ((!ignoreNull || block.getCollisionBoundingBox(state, world, pos) != Block.NULL_AABB)
            && block.canCollideCheck(state, liquids)) {
            RayTraceResult initial = block.collisionRayTrace(state, world, pos, point, end);
            if (initial != null) return initial;
        }
        RayTraceResult last = null;
        for (int visited = 0; visited <= 200; visited++) {
            if (hasNaN(point)) return null;
            if (voxel[0] == goal[0] && voxel[1] == goal[1] && voxel[2] == goal[2]) break;
            double[] base = xyz(point);
            double[] destination = xyz(end);
            double[] delta = new double[3];
            double[] boundary = new double[3];
            double[] time = {999.0,999.0,999.0};
            for (int axis=0;axis<3;axis++) {
                delta[axis] = destination[axis] - base[axis];
                if (goal[axis] != voxel[axis]) {
                    boundary[axis] = goal[axis] > voxel[axis] ? (double)voxel[axis] + 1.0 : (double)voxel[axis];
                    time[axis] = (boundary[axis] - base[axis]) / delta[axis];
                    if (time[axis] == 0.0) time[axis] = -0.0001;
                } else {
                    boundary[axis] = 999.0;
                }
            }
            int axis = time[0] < time[1] && time[0] < time[2] ? 0 : (time[1] < time[2] ? 1 : 2);
            EnumFacing face = goal[axis] > voxel[axis] ? INCREASING[axis] : DECREASING[axis];
            for (int i=0;i<3;i++) base[i] = i == axis ? boundary[axis] : base[i] + delta[i] * time[axis];
            point = new Vec3d(base[0],base[1],base[2]);
            voxel = cell(point);
            if (face == DECREASING[axis]) voxel[axis]--;
            pos = position(voxel);
            state = read.apply(pos);
            block = state.getBlock();
            if (ignoreNull && block.getCollisionBoundingBox(state, world, pos) == Block.NULL_AABB) continue;
            if (!block.canCollideCheck(state, liquids)) {
                last = new RayTraceResult(RayTraceResult.Type.MISS, point, face, pos);
                continue;
            }
            RayTraceResult hit = block.collisionRayTrace(state, world, pos, point, end);
            if (hit != null) return hit;
        }
        return returnLast ? last : null;
    }

    private static boolean hasNaN(Vec3d v) {return Double.isNaN(v.x)||Double.isNaN(v.y)||Double.isNaN(v.z);}
    private static int[] cell(Vec3d v) {return new int[]{MathHelper.floor(v.x),MathHelper.floor(v.y),MathHelper.floor(v.z)};}
    private static double[] xyz(Vec3d v) {return new double[]{v.x,v.y,v.z};}
    private static BlockPos position(int[] cell) {return new BlockPos(cell[0],cell[1],cell[2]);}
}
