package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyPlayerEventSlot {
    public static final String ABI = "forge1122-legacy-player-event-slot/1";
    private static final Object ANCHOR = link();

    private LegacyPlayerEventSlot() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            EntityPlayer unused = ((PlayerEvent) null).entityPlayer;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requirePlayerEventSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static EntityPlayer player(String requested, PlayerEvent event) {
        requirePlayerEventSlot(requested);
        return event.entityPlayer;
    }
}
