package com.modporter.compat.forge1192.durability;

import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.DigDurabilityEnchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

public final class LegacyItemDamage {
    private LegacyItemDamage() {}

    public static boolean hurt(ItemStack stack, int damage, Random random, Void noPlayer) {
        if (!stack.isDamageableItem()) return false;
        if (damage > 0) {
            // The old Forge call used stored tags. The new general API also
            // dispatches mod-defined Item enchantment overrides.
            int storedLevel = EnchantmentHelper.getTagEnchantmentLevel(Enchantments.UNBREAKING, stack);
            if (storedLevel > 0) {
                RandomSource borrowed = borrow(random);
                int ignored = 0;
                for (int attempt = 0; attempt < damage; attempt++) {
                    if (DigDurabilityEnchantment.shouldIgnoreDurabilityDrop(stack, storedLevel, borrowed)) ignored++;
                }
                damage -= ignored;
            }
            if (damage <= 0) return false;
        }
        int updated = stack.getDamageValue() + damage;
        stack.setDamageValue(updated);
        return updated >= stack.getMaxDamage();
    }

    static RandomSource borrow(Random random) {
        return random == null ? null : new Borrowed(random);
    }

    private static final class Borrowed implements RandomSource {
        private final Random original;

        private Borrowed(Random original) {
            this.original = original;
        }

        @Override public float nextFloat() { return original.nextFloat(); }
        @Override public int nextInt(int bound) { return original.nextInt(bound); }

        private static UnsupportedOperationException unproved() {
            return new UnsupportedOperationException("Unexpected draw in native no-player durability");
        }

        @Override public RandomSource fork() { throw unproved(); }
        @Override public PositionalRandomFactory forkPositional() { throw unproved(); }
        @Override public void setSeed(long seed) { throw unproved(); }
        @Override public int nextInt() { throw unproved(); }
        @Override public long nextLong() { throw unproved(); }
        @Override public boolean nextBoolean() { throw unproved(); }
        @Override public double nextDouble() { throw unproved(); }
        @Override public double nextGaussian() { throw unproved(); }
    }
}
