package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraft.util.math.BlockPos;
import net.minecraftforge.event.terraingen.DecorateBiomeEvent;
import net.minecraftforge.event.terraingen.DecorateBiomeEvent.Decorate;
import net.minecraftforge.event.terraingen.DecorateBiomeEvent.Decorate.EventType;

/** Field reads, not overridable getters. The event origin is not its placement position. */
public final class NativeDecorationSlots {
    public static final String ABI = "forge1122-native-decoration-slots/2";
    private static final Object ANCHOR = link();

    private NativeDecorationSlots() {}

    @SuppressWarnings("deprecation") // The old slot is pos, now deprecated but still stored.
    private static Object link() {
        try {
            BlockPos origin = ((DecorateBiomeEvent) null).pos;
            throw new AssertionError();
        } catch (NullPointerException resolved) {
            // The VM must resolve the field and check access before checking null.
        }
        try {
            EventType type = ((Decorate) null).type;
            throw new AssertionError();
        } catch (NullPointerException resolved) {
            // Linking failed fields must never be replaced by calls to virtual getters.
        }
        return new Object();
    }

    public static Object require(String abi) {
        if (!ABI.equals(abi)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + abi);
        }
        return ANCHOR;
    }

    public static EventType type(String abi, Decorate event) {
        require(abi);
        return event.type;
    }

    @SuppressWarnings("deprecation")
    public static BlockPos origin(String abi, DecorateBiomeEvent event) {
        require(abi);
        return event.pos;
    }
}
