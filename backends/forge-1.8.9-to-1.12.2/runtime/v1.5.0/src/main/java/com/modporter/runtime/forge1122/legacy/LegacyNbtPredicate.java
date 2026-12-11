package com.modporter.runtime.forge1122.legacy;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** The legacy asymmetric comparison, including virtual list-size dispatch. */
public final class LegacyNbtPredicate {
    public static final String ABI = "forge1122-legacy-nbt-predicate/1";
    private static final Object ANCHOR = new Object();

    private LegacyNbtPredicate() {}

    public static Object requirePredicate(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy NBT predicate requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static boolean matches(String requested, NBTBase pattern, NBTBase candidate, boolean unorderedLists) {
        requirePredicate(requested);
        return match(pattern, candidate, unorderedLists);
    }

    private static boolean match(NBTBase pattern, NBTBase candidate, boolean unorderedLists) {
        if (pattern == candidate || pattern == null) return true;
        if (candidate == null || pattern.getClass() != candidate.getClass()) return false;
        if (pattern instanceof NBTTagCompound) {
            NBTTagCompound expected = (NBTTagCompound) pattern;
            NBTTagCompound received = (NBTTagCompound) candidate;
            for (String key : expected.getKeySet()) {
                if (!match(expected.getTag(key), received.getTag(key), unorderedLists)) return false;
            }
            return true;
        }
        if (unorderedLists && pattern instanceof NBTTagList) {
            return matchList((NBTTagList) pattern, (NBTTagList) candidate);
        }
        return pattern.equals(candidate);
    }

    private static boolean matchList(NBTTagList pattern, NBTTagList candidate) {
        // Both initial checks and every loop condition intentionally dispatch the
        // virtual size method. Preserve repeats and interleaving with get(index).
        if (pattern.tagCount() == 0) return candidate.tagCount() == 0;
        for (int i = 0; i < pattern.tagCount(); i++) {
            NBTBase wanted = pattern.get(i);
            boolean found = false;
            for (int j = 0; j < candidate.tagCount(); j++) {
                if (match(wanted, candidate.get(j), true)) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }
}
