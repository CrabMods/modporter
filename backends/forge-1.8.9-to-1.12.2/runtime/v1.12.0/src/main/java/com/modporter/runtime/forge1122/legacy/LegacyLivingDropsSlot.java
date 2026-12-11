package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import net.minecraft.entity.item.EntityItem;
import net.minecraftforge.event.entity.living.LivingDropsEvent;

/** Reads the original live drops list, not a copy or the result of a new virtual accessor. */
public final class LegacyLivingDropsSlot {
    public static final String ABI = "forge1122-legacy-living-drops-slot/1";
    private static final Object ANCHOR = new Object();
    private static final Field DROPS = resolve();

    private LegacyLivingDropsSlot() {}

    private static Field resolve() {
        try {
            Field slot = LivingDropsEvent.class.getDeclaredField("drops");
            Type generic = slot.getGenericType();
            if (slot.getType() != List.class || slot.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)
                    || !(generic instanceof ParameterizedType)
                    || ((ParameterizedType) generic).getRawType() != List.class) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy drops list slot shape changed");
            }
            Type[] element = ((ParameterizedType) generic).getActualTypeArguments();
            if (element.length != 1 || element[0] != EntityItem.class) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy drops element shape changed");
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native living drops slot", failure);
        }
    }

    public static Object requireLivingDropsSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy drops slot requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    @SuppressWarnings("unchecked")
    public static List<EntityItem> read(String requested, LivingDropsEvent event) {
        requireLivingDropsSlot(requested);
        try {
            return (List<EntityItem>) DROPS.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native living drops slot", failure);
        }
    }
}
