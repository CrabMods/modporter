package com.modporter.runtime.forge1122.legacy;
import net.minecraft.entity.EntityCreature;
public final class LegacyMeleeRuntimeAbi {
    public static final String CAPABILITY = "forge1122-legacy-melee-task/1";
    private static final Object ANCHOR = new Object();
    private LegacyMeleeRuntimeAbi() {}
    public static Object requireMeleeTask(String requested) {
        if (!CAPABILITY.equals(requested))
            throw new LinkageError("MODPORTER_ABI_MISMATCH: melee task requires " + requested + ", loaded capability is " + CAPABILITY);
        return ANCHOR;
    }
}
