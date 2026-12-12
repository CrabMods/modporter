package com.modporter.runtime.forge1122.legacy.nativeevents;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_legacy_runtime_1122", name = "ModPorter native event and stack slots",
     version = "2.2.0", acceptedMinecraftVersions = "[1.12.2]")
public final class LegacyRuntimeMod {
    @Mod.EventHandler public void checkAccess(FMLPreInitializationEvent event) {
        NativeDecorationSlots.require(NativeDecorationSlots.ABI);
    }
}
