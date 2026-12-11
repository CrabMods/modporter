package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraftforge.event.entity.living.LivingHurtEvent;

/** Preserve access to the native, non-virtual legacy damage slot. */
public final class LegacyHurtAmount {
    public static final String ABI = "forge1122-legacy-hurt-amount/1";
    private static final Object ANCHOR = new Object();
    private static final Field AMOUNT = nativeSlot();

    private LegacyHurtAmount() {}

    private static Field nativeSlot() {
        try {
            final Field slot = LivingHurtEvent.class.getDeclaredField("amount");
            if (slot.getType() != float.class || slot.getModifiers() != Modifier.PRIVATE) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy hurt slot is not private mutable float");
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native legacy hurt slot", failure);
        }
    }

    public static Object requireHurtAmount(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy hurt amount requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static float read(String requested, LivingHurtEvent event) {
        requireHurtAmount(requested);
        try {
            return AMOUNT.getFloat(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: native legacy hurt slot became inaccessible", failure);
        }
    }

    public static float assign(String requested, LivingHurtEvent event, float value) {
        requireHurtAmount(requested);
        try {
            AMOUNT.setFloat(event, value);
            return value;
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: native legacy hurt slot became inaccessible", failure);
        }
    }
}
