package com.modporter.runtime.forge1122.stateview;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_state_view_1122", name = "ModPorter isolated state views",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        NativeStateViews.require(NativeStateViews.ABI);
    }
}
