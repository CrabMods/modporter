package com.modporter.probe1201;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.forgespi.language.IModInfo;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Universal Forge 1.20.1 probe mod. Zero hardcoded mod IDs.
 */
@Mod(ModporterProbe1201Mod.MOD_ID)
public final class ModporterProbe1201Mod {
    public static final String MOD_ID = "modporterprobe";

    public ModporterProbe1201Mod() {
        String mode = System.getProperty("modporter.probe.mode", "").trim();
        if (mode.isEmpty()) {
            return;
        }
        MinecraftForge.EVENT_BUS.register(ServerWorldProbe1201.class);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            MinecraftForge.EVENT_BUS.register(ClientWorldProbe1201.class);
        }
    }

    public static Set<String> resolveTargetNamespaces() {
        Set<String> ids = new LinkedHashSet<>();
        String prop = System.getProperty("modporter.probe.targetModIds", "").trim();
        if (!prop.isEmpty()) {
            Arrays.stream(prop.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !MOD_ID.equals(s) && !"minecraft".equals(s) && !"forge".equals(s))
                .forEach(ids::add);
        }
        if (ids.isEmpty()) {
            for (IModInfo info : ModList.get().getMods()) {
                String id = info.getModId();
                if (!"minecraft".equals(id) && !"forge".equals(id) && !MOD_ID.equals(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }
}
