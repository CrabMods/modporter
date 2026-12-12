package com.modporter.runtime.forge1122.registry;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_block_keys_1122", name = "ModPorter legacy block keys",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        NativeBlockKeys.require(NativeBlockKeys.ABI);
    }
}
