package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.item.ItemStack;

/** A raw signed field read. getCount() instead returns zero for the target's cached empty state. */
public final class LegacyStackCount {
    public static final String ABI = "forge1122-native-stack-count/2";
    private static final Object ANCHOR = link();

    private LegacyStackCount() {}

    private static Object link() {
        NativeDecorationSlots.require(NativeDecorationSlots.ABI);
        LegacyStackItemTagComparison.requireStackItemTagComparison(LegacyStackItemTagComparison.ABI);
        try {
            int ignored = ((ItemStack) null).stackSize;
            throw new AssertionError();
        } catch (NullPointerException resolved) {
            // Exact field resolution and access checks must have succeeded first.
            return new Object();
        }
    }

    public static Object require(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static int read(String requested, ItemStack stack) {
        require(requested);
        return stack.stackSize;
    }
}
