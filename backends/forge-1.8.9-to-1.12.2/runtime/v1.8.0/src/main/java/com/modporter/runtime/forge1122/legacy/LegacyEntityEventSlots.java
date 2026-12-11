package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.living.LivingEvent;

/** Preserve original, non-virtual field reads for the two base Forge event entity slots. */
public final class LegacyEntityEventSlots {
    public static final String ABI = "forge1122-legacy-entity-event-slots/1";
    private static final Object ANCHOR = new Object();
    private static final Field ENTITY = slot(EntityEvent.class, "entity", Entity.class);
    private static final Field LIVING = slot(LivingEvent.class, "entityLiving", EntityLivingBase.class);

    private LegacyEntityEventSlots() {}

    private static Field slot(Class<?> owner, String name, Class<?> expected) {
        try {
            final Field field = owner.getDeclaredField(name);
            if (field.getType() != expected || field.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy entity event slot shape changed: " + name);
            }
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native legacy entity event slot: " + name, failure);
        }
    }

    public static Object requireEntityEventSlots(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy entity event slots require "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static Entity entity(String requested, EntityEvent event) {
        requireEntityEventSlots(requested);
        return (Entity) read(ENTITY, event);
    }

    public static EntityLivingBase living(String requested, LivingEvent event) {
        requireEntityEventSlots(requested);
        return (EntityLivingBase) read(LIVING, event);
    }

    private static Object read(Field field, EntityEvent event) {
        try {
            return field.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: required native legacy entity event slot is inaccessible", failure);
        }
    }
}
