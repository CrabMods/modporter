package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.world.World;
import net.minecraftforge.event.world.WorldEvent;

/** Reads the same native WorldEvent slot as the old public final field, without virtual dispatch. */
public final class LegacyWorldEventSlot {
    public static final String ABI = "forge1122-legacy-world-event-slot/1";
    private static final Object ANCHOR = new Object();
    private static final Field WORLD = nativeSlot();

    private LegacyWorldEventSlot() {}

    private static Field nativeSlot() {
        try {
            final Field slot = WorldEvent.class.getDeclaredField("world");
            if (slot.getType() != World.class || slot.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy world event slot is not private final World");
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native legacy world event slot", failure);
        }
    }

    public static Object requireWorldEventSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy world event slot requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static World read(String requested, WorldEvent event) {
        requireWorldEventSlot(requested);
        try {
            return (World) WORLD.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: required native legacy world event slot is inaccessible", failure);
        }
    }
}
