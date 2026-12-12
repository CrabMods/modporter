package com.modporter.runtime.forge1122.dimension;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_provider_slot_1122", name = "ModPorter legacy provider slot",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        ProviderId.require(ProviderId.ABI);
    }
}
