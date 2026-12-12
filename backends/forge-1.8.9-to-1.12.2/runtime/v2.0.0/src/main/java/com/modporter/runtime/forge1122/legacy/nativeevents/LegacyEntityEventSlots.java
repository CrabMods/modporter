package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.living.LivingEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyEntityEventSlots {
    public static final String ABI = "forge1122-legacy-entity-event-slots/1";
    private static final Object ANCHOR = link();

    private LegacyEntityEventSlots() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            Entity unused = ((EntityEvent) null).entity;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        try {
            EntityLivingBase unused = ((LivingEvent) null).entityLiving;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requireEntityEventSlots(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static Entity entity(String requested, EntityEvent event) {
        requireEntityEventSlots(requested);
        return event.entity;
    }

    public static EntityLivingBase living(String requested, LivingEvent event) {
        requireEntityEventSlots(requested);
        return event.entityLiving;
    }
}
