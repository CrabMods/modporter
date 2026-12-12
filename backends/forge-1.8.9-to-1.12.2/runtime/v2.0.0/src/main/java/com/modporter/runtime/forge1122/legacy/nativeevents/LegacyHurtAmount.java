package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraftforge.event.entity.living.LivingHurtEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyHurtAmount {
    public static final String ABI = "forge1122-legacy-hurt-amount/1";
    private static final Object ANCHOR = link();

    private LegacyHurtAmount() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            float unused = ((LivingHurtEvent) null).amount;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requireHurtAmount(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static float read(String requested, LivingHurtEvent event) {
        requireHurtAmount(requested);
        return event.amount;
    }

    public static float assign(String requested, LivingHurtEvent event, float value) {
        requireHurtAmount(requested);
        return event.amount = value;
    }
}
