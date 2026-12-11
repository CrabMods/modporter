package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.util.DamageSource;
import net.minecraftforge.event.entity.living.LivingAttackEvent;

/** Preserves native field reads even when an authored subtype overrides the newer getters. */
public final class LegacyLivingAttackSlots {
    public static final String ABI = "forge1122-legacy-living-attack-slots/1";
    private static final Object ANCHOR = new Object();
    private static final Field SOURCE = resolve("source", DamageSource.class);
    private static final Field AMOUNT = resolve("amount", Float.TYPE);

    private LegacyLivingAttackSlots() {}

    private static Field resolve(String name, Class<?> type) {
        try {
            Field slot = LivingAttackEvent.class.getDeclaredField(name);
            if (slot.getType() != type || slot.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy attack slot shape changed: " + name);
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible legacy attack slot: " + name, failure);
        }
    }

    public static Object requireLivingAttackSlots(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy attack slots require "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static DamageSource source(String requested, LivingAttackEvent event) {
        requireLivingAttackSlots(requested);
        try {
            return (DamageSource) SOURCE.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible legacy attack source", failure);
        }
    }

    public static float amount(String requested, LivingAttackEvent event) {
        requireLivingAttackSlots(requested);
        try {
            return AMOUNT.getFloat(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible legacy attack amount", failure);
        }
    }
}
