package com.modporter.runtime.forge1122.legacy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;

/** Reads the original declared player field; the target public getter is virtual. */
public final class LegacyPlayerEventSlot {
    public static final String ABI = "forge1122-legacy-player-event-slot/1";
    private static final Object ANCHOR = new Object();
    private static final Field PLAYER = resolvePlayer();

    private LegacyPlayerEventSlot() {}

    private static Field resolvePlayer() {
        try {
            Field slot = PlayerEvent.class.getDeclaredField("entityPlayer");
            if (slot.getType() != EntityPlayer.class || slot.getModifiers() != (Modifier.PRIVATE | Modifier.FINAL)) {
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy player event slot shape changed");
            }
            slot.setAccessible(true);
            return slot;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible native legacy player event slot", failure);
        }
    }

    public static Object requirePlayerEventSlot(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy player event slot requires "
                    + requested + ", loaded capability is " + ABI);
        }
        return ANCHOR;
    }

    public static EntityPlayer player(String requested, PlayerEvent event) {
        requirePlayerEventSlot(requested);
        try {
            return (EntityPlayer) PLAYER.get(event);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: required native legacy player event slot is inaccessible", failure);
        }
    }
}

