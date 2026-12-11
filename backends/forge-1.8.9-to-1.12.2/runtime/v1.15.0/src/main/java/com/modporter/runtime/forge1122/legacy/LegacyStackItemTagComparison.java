package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/** Exact old raw-item equality, composed with the existing attached-tag comparison. */
public final class LegacyStackItemTagComparison {
    public static final String ABI = "forge1122-legacy-stack-item-tag-comparison/1";
    private static final Object ANCHOR = new Object();
    private static final Field ITEM = slot("item", "field_151002_e", Item.class, Modifier.PRIVATE | Modifier.FINAL);
    private static final Field DAMAGE = slot("itemDamage", "field_77991_e", int.class, 0);

    private LegacyStackItemTagComparison() {}

    private static Field slot(String mcp, String srg, Class<?> type, int expectedModifiers) {
        try {
            Field match = null;
            for (Field candidate : ItemStack.class.getDeclaredFields()) {
                if (!mcp.equals(candidate.getName()) && !srg.equals(candidate.getName())) continue;
                if (match != null || candidate.getDeclaringClass() != ItemStack.class ||
                    candidate.getType() != type || candidate.getModifiers() != expectedModifiers) {
                    throw new LinkageError("MODPORTER_ABI_MISMATCH: ambiguous or incompatible ItemStack slot " + srg);
                }
                match = candidate;
            }
            if (match == null) throw new LinkageError("MODPORTER_ABI_MISMATCH: missing ItemStack slot " + srg);
            match.setAccessible(true);
            return match;
        } catch (RuntimeException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: cannot access ItemStack slot " + srg, failure);
        }
    }

    public static Object requireStackItemTagComparison(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy stack item/tag comparison requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static boolean sameItem(String requested, ItemStack left, ItemStack right) {
        requireStackItemTagComparison(requested);
        if (left == null) throw new NullPointerException();
        if (right == null) return false;
        try {
            return ITEM.get(left) == ITEM.get(right) && DAMAGE.getInt(left) == DAMAGE.getInt(right);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: exact raw ItemStack comparison slot became inaccessible", failure);
        }
    }

    public static boolean sameTags(String requested, ItemStack left, ItemStack right) {
        requireStackItemTagComparison(requested);
        return LegacyStackTagEquality.same(LegacyStackTagEquality.ABI, left, right);
    }
}
