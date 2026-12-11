package com.modporter.compat.forge1192.predicate;

import java.util.List;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;

/** Keeps the original caller evaluation order and the exact singleton list factory. */
public final class LegacyBlockPredicates {
    private LegacyBlockPredicates() {}

    public static BlockPredicate matchesBlock(Block block, Vec3i offset) {
        return BlockPredicate.matchesBlocks(offset, List.of(block));
    }
}
