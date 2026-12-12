package com.modporter.validation.item43;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

/** Centred on a disposable, user-launched integrated world. Not a mod dependency or a headless client. */
@Mod(SupportTrial.ID)
public final class ItemActionProbe {
    public ItemActionProbe() {
        SupportTrial.require(FMLEnvironment.dist == Dist.CLIENT && "client".equals(SupportTrial.MODE),
                "Client item witness needs a prepared local launch");
    }
}
