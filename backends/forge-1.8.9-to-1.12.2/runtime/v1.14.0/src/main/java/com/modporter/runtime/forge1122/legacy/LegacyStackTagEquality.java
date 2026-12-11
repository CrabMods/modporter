package com.modporter.runtime.forge1122.legacy;

import net.minecraft.item.ItemStack;

/** Compare the attached old NBT only, with the original left-hand dispatch and nullable stacks. */
public final class LegacyStackTagEquality {
    public static final String ABI = "forge1122-legacy-stack-tag-equality/1";
    private static final Object ANCHOR = new Object();

    private LegacyStackTagEquality() {}

    public static Object requireStackTagEquality(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy stack tag equality require "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static boolean same(String requested, ItemStack left, ItemStack right) {
        requireStackTagEquality(requested);
        if (left == null) return right == null;
        if (right == null) return false;
        if (left.getTagCompound() == null && right.getTagCompound() != null) return false;
        return left.getTagCompound() == null || left.getTagCompound().equals(right.getTagCompound());
    }
}
