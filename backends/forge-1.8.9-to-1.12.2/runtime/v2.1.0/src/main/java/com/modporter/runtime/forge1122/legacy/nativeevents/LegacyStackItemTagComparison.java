package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/** Forge 1.8.9 compares raw item identity, raw damage, then the attached tag, not caps or counts. */
public final class LegacyStackItemTagComparison {
    public static final String ABI = "forge1122-native-stack-item-tag-comparison/2";
    private static final Object ANCHOR = link();

    private LegacyStackItemTagComparison() {}

    // Resolve exact Fieldrefs before returning a live ABI. Never swallow linkage errors.
    private static Object link() {
        NativeEventSlots.requireNativeEventSlots(NativeEventSlots.ABI);
        try {
            Item item = ((ItemStack) null).item;
            throw new AssertionError();
        } catch (NullPointerException resolved) {
            // Resolution and visibility checks precede the null check.
        }
        try {
            int damage = ((ItemStack) null).itemDamage;
            throw new AssertionError();
        } catch (NullPointerException resolved) {
            // Both native slots resolved.
        }
        return new Object();
    }

    public static Object requireStackItemTagComparison(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static boolean sameItem(String requested, ItemStack left, ItemStack right) {
        requireStackItemTagComparison(requested);
        if (left == null) throw new NullPointerException();
        return right != null && left.item == right.item && left.itemDamage == right.itemDamage;
    }

    public static boolean sameTags(String requested, ItemStack left, ItemStack right) {
        requireStackItemTagComparison(requested);
        if (left == null) return right == null;
        if (right == null) return false;
        // The exact final 2859 ItemStack getter is a direct, unconditional tag-field read.
        if (left.getTagCompound() == null && right.getTagCompound() != null) return false;
        return left.getTagCompound() == null || left.getTagCompound().equals(right.getTagCompound());
    }
}
