package com.modporter.runtime.forge1122.legacy;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagList;

/** 1.8.9 read order and representation, without the target empty-stack/registry lookup. */
public final class LegacyEnchantmentLevel {
    public static final String ABI = "forge1122-legacy-enchantment-level/1";
    private static final Object ANCHOR = new Object();

    private LegacyEnchantmentLevel() {}

    public static Object requireEnchantmentLevel(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy enchantment level require "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static int read(String requested, int legacyId, ItemStack stack) {
        requireEnchantmentLevel(requested);
        if (stack == null) return 0;
        final NBTTagList tags = stack.getEnchantmentTagList();
        if (tags == null) return 0;
        for (int i = 0; i < tags.tagCount(); i++) {
            final int id = tags.getCompoundTagAt(i).getShort("id");
            final int level = tags.getCompoundTagAt(i).getShort("lvl");
            if (id == legacyId) return level;
        }
        return 0;
    }
}
