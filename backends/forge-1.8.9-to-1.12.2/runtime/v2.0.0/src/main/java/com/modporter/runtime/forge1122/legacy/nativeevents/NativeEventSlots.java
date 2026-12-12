package com.modporter.runtime.forge1122.legacy.nativeevents;

/** Exact non-virtual event field ABI. The seven helpers resolve all nine fields on linkage. */
public final class NativeEventSlots {
    public static final String ABI = "forge1122-native-event-slots/2";
    private static final Object ANCHOR = new Object();

    private NativeEventSlots() {}

    public static Object requireNativeEventSlots(String requested) {
        if (!ABI.equals(requested)) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: expected " + ABI + ", got " + requested);
        }
        LegacyHurtAmount.requireHurtAmount(LegacyHurtAmount.ABI);
        LegacyWorldEventSlot.requireWorldEventSlot(LegacyWorldEventSlot.ABI);
        LegacyEntityEventSlots.requireEntityEventSlots(LegacyEntityEventSlots.ABI);
        LegacyPlayerEventSlot.requirePlayerEventSlot(LegacyPlayerEventSlot.ABI);
        LegacyPlayerCloneSlot.requirePlayerCloneSlot(LegacyPlayerCloneSlot.ABI);
        LegacyLivingAttackSlots.requireLivingAttackSlots(LegacyLivingAttackSlots.ABI);
        LegacyLivingDropsSlot.requireLivingDropsSlot(LegacyLivingDropsSlot.ABI);
        return ANCHOR;
    }
}
