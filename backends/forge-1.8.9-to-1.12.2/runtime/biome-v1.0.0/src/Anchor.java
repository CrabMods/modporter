package com.modporter.runtime.forge1122.biome;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = "modporter_biome_tags_1122", name = "ModPorter legacy biome dictionary",
     version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public final class Anchor {
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        NativeBiomeTags.require(NativeBiomeTags.ABI);
    }
}
