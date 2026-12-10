package org.modporter.runtime.forge1192.smithing;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** Shared serializer/template registry only. Station gameplay and acquisition are independent opt-ins. */
@Mod("modporter_smithing_runtime_1192")
public final class SmithingDatagenRuntime {
    public SmithingDatagenRuntime() {
        var modBus=FMLJavaModLoadingContext.get().getModEventBus();
        SmithingCore.register(modBus);
        SmithingTemplates.register(modBus);
    }
}
