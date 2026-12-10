package com.modporter.compat.forge1192;

import java.util.Random;
import net.minecraft.util.RandomSource;

public final class ExactBorrowedDurabilityRandom {
    private static final class Probe extends Random {
        int boundedCalls, floatCalls;
        Probe(long seed) { super(seed); }
        @Override public int nextInt(int bound) {
            boundedCalls++;
            return super.nextInt(bound);
        }
        @Override public float nextFloat() {
            floatCalls++;
            return super.nextFloat();
        }
    }

    public static void main(String[] args) {
        if (LegacyItemDamage.borrow(null) != null) throw new AssertionError("original null not preserved");
        int cases = 0;
        for (int seed = -16; seed < 16; seed++) {
            var expected = new Probe(seed);
            var actual = new Probe(seed);
            RandomSource bridge = LegacyItemDamage.borrow(actual);
            for (int i = 0; i < 5000; i++) {
                boolean armor = i % 3 < 2;
                int level = 1 + i % 17;
                boolean oldIgnore = (!armor || expected.nextFloat() >= 0.6F) && expected.nextInt(level + 1) > 0;
                boolean newIgnore = (!armor || bridge.nextFloat() >= 0.6F) && bridge.nextInt(level + 1) > 0;
                if (oldIgnore != newIgnore || expected.boundedCalls != actual.boundedCalls ||
                    expected.floatCalls != actual.floatCalls || expected.nextLong() != actual.nextLong())
                    throw new AssertionError("caller draws, dispatch or continuation differ");
                cases++;
            }
            try {
                bridge.setSeed(1L);
                throw new AssertionError("unproven reseed must fail visibly");
            } catch (UnsupportedOperationException expectedRefusal) {
                if (expected.nextInt() != actual.nextInt()) throw new AssertionError("caller was reseeded");
            }
        }
        System.out.println("BORROWED_DURABILITY_NATIVE_INTERFACE cases=" + cases + " oldObjectContinuation=true");
    }
}
