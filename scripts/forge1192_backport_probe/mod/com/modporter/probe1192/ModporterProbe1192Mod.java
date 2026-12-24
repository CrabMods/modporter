package com.modporter.probe1192;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

import java.util.LinkedHashSet;
import java.util.Set;

/** Universal Forge 1.19.2 probe mod verifying registered content, persistence, dimensions, and client renderers. */
@Mod("modporterprobe")
public final class ModporterProbe1192Mod {
    public ModporterProbe1192Mod() {
        String mode = System.getProperty("modporter.probe.mode", "").trim();
        if ("server-initial".equals(mode) || "server-reopen".equals(mode)) {
            MinecraftForge.EVENT_BUS.register(ServerWorldProbe1192.class);
        } else if ("client".equals(mode) && FMLEnvironment.dist == Dist.CLIENT) {
            MinecraftForge.EVENT_BUS.register(ClientWorldProbe1192.class);
        }
    }

    public static Set<String> resolveTargetNamespaces() {
        String raw = System.getProperty("modporter.probe.targets", "").trim();
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
}
