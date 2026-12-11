package com.modporter.compat.forge1192.loot.mixin;

import com.modporter.compat.forge1192.loot.NamedLootSeedState;

import net.minecraft.world.level.levelgen.Xoroshiro128PlusPlus;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Xoroshiro128PlusPlus.class, remap = false)
interface NamedLootPairAccessor {
    @Accessor(value = "f_190089_", remap = false)
    long modporter$namedLootSeedLow();
    @Accessor(value = "f_190090_", remap = false)
    long modporter$namedLootSeedHigh();
}

@Mixin(value = XoroshiroRandomSource.class, remap = false)
abstract class NamedLootSourceAccessor implements NamedLootSeedState {
    @Accessor(value = "f_190099_", remap = false)
    abstract Xoroshiro128PlusPlus modporter$namedLootNativeState();

    @Override public final long[] modporter$namedLootSeedState() {
        var nativeState = (NamedLootPairAccessor)(Object) this.modporter$namedLootNativeState();
        return new long[]{nativeState.modporter$namedLootSeedLow(), nativeState.modporter$namedLootSeedHigh()};
    }
}
