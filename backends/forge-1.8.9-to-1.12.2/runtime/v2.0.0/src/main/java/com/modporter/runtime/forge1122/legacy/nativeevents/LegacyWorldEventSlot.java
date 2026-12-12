package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.world.World;
import net.minecraftforge.event.world.WorldEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyWorldEventSlot {
    public static final String ABI = "forge1122-legacy-world-event-slot/1";
    private static final Object ANCHOR = link();

    private LegacyWorldEventSlot() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            World unused = ((WorldEvent) null).world;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requireWorldEventSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static World read(String requested, WorldEvent event) {
        requireWorldEventSlot(requested);
        return event.world;
    }
}
