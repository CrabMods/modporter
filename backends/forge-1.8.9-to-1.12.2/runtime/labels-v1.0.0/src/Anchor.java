package com.modporter.runtime.forge1122.labels;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_language_labels_1122", name = "ModPorter legacy language labels",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        NativeLabels.require(NativeLabels.ABI);
    }
}
