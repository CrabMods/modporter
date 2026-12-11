package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;

/** Preserves the original non-virtual source-player read for native clone events. */
public final class LegacyPlayerCloneSlot {
    public static final String ABI = "forge1122-legacy-player-clone-slot/1";
    private static final Object ANCHOR = new Object();
    private static final Field ORIGINAL = resolveOriginal();

    private LegacyPlayerCloneSlot() {}

    private static Field resolveOriginal() {
        try {
            Field slot = PlayerEvent.Clone.class.getDeclaredField("original");
            if (slot.getType() != EntityPlayer.class || slot.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy clone original-player slot shape changed");
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native legacy clone original-player slot", failure);
        }
    }

    public static Object requirePlayerCloneSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy clone original-player slot requires "
                    + requested + ", loaded capability is " + ABI);
        }
        LegacyPlayerEventSlot.requirePlayerEventSlot(LegacyPlayerEventSlot.ABI);
        return ANCHOR;
    }

    public static EntityPlayer player(String requested, PlayerEvent.Clone event) {
        requirePlayerCloneSlot(requested);
        return LegacyPlayerEventSlot.player(LegacyPlayerEventSlot.ABI, event);
    }

    public static EntityPlayer original(String requested, PlayerEvent.Clone event) {
        requirePlayerCloneSlot(requested);
        try {
            return (EntityPlayer) ORIGINAL.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: required native legacy clone original-player slot is inaccessible", failure);
        }
    }
}

