package com.modporter.runtime.forge1122.legacy.nativeevents;

import java.util.List;
import net.minecraft.entity.item.EntityItem;
import net.minecraftforge.event.entity.living.LivingDropsEvent;

/** Non-virtual event slot access; visibility is declared in the shared FMLAT. */
public final class LegacyLivingDropsSlot {
    public static final String ABI = "forge1122-legacy-living-drops-slot/1";
    private static final Object ANCHOR = link();

    private LegacyLivingDropsSlot() {}

    // Resolve each exact Fieldref once, before accepting this capability. JVM field
    // resolution and access checks precede the null check. Never swallow linkage errors.
    private static Object link() {
        try {
            List<EntityItem> unused = ((LivingDropsEvent) null).drops;
            throw new AssertionError();
        } catch (NullPointerException linked) {
            // The JVM resolved the native field.
        }
        return new Object();
    }

    public static Object requireLivingDropsSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        return ANCHOR;
    }

    public static List<EntityItem> read(String requested, LivingDropsEvent event) {
        requireLivingDropsSlot(requested);
        return event.drops;
    }
}
