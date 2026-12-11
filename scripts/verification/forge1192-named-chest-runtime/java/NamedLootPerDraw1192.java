package com.modporter.compat.forge1192.loot;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.saveddata.SavedData;

/** A native lifetime wrapper, not a copy, preserving per-operation dirty semantics. */
final class NamedLootPerDraw1192 implements RandomSource {
    private final SavedData data;
    private final RandomSource delegate;
    NamedLootPerDraw1192(SavedData data, RandomSource delegate) {
        this.data = data;
        this.delegate = delegate;
    }
    private RandomSource draw() { data.setDirty(); return delegate; }
    @Override public RandomSource fork() { return draw().fork(); }
    @Override public PositionalRandomFactory forkPositional() { return draw().forkPositional(); }
    @Override public void setSeed(long seed) { draw().setSeed(seed); }
    @Override public int nextInt() { return draw().nextInt(); }
    @Override public int nextInt(int bound) { return draw().nextInt(bound); }
    @Override public long nextLong() { return draw().nextLong(); }
    @Override public boolean nextBoolean() { return draw().nextBoolean(); }
    @Override public float nextFloat() { return draw().nextFloat(); }
    @Override public double nextDouble() { return draw().nextDouble(); }
    @Override public double nextGaussian() { return draw().nextGaussian(); }
}
