package com.modporter.runtime.forge1122.registration;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_reg_1122", name = "ModPorter legacy block registration",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        NativeBlockRegistration.require(NativeBlockRegistration.ABI);
    }
}
