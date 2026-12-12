package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.util.DamageSource;
import net.minecraftforge.event.entity.living.LivingAttackEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyLivingAttackSlots {
    public static final String ABI = "forge1122-legacy-living-attack-slots/1";
    private static final Object ANCHOR = link();

    private LegacyLivingAttackSlots() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            DamageSource unused = ((LivingAttackEvent) null).source;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        try {
            float unused = ((LivingAttackEvent) null).amount;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requireLivingAttackSlots(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static DamageSource source(String requested, LivingAttackEvent event) {
        requireLivingAttackSlots(requested);
        return event.source;
    }

    public static float amount(String requested, LivingAttackEvent event) {
        requireLivingAttackSlots(requested);
        return event.amount;
    }
}
