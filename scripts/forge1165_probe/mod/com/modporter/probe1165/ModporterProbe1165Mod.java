package com.modporter.probe1165;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.server.FMLServerStartedEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Paired Forge 1.16.5 verification probe mod. Activated when `-Dmodporter.probe.role=server|client`
 * is passed in isolated server and hidden client test sessions.
 */
@Mod(ModporterProbe1165Mod.MOD_ID)
public final class ModporterProbe1165Mod {
    public static final String MOD_ID = "modporter_probe1165";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    public ModporterProbe1165Mod() {
        String role = System.getProperty("modporter.probe.role", "").trim();
        LOGGER.info("MODPORTER1165_PROBE_BOOT role={}", role);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onClientSetup);
        MinecraftForge.EVENT_BUS.register(this);
        if ("client".equalsIgnoreCase(role)) {
            ClientWorldProbe1165.install();
        }
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        if ("client".equalsIgnoreCase(System.getProperty("modporter.probe.role", "").trim())) {
            ClientWorldProbe1165.onClientSetup();
        }
    }

    @SubscribeEvent
    public void onServerStarted(FMLServerStartedEvent event) {
        String role = System.getProperty("modporter.probe.role", "").trim();
        if ("server".equalsIgnoreCase(role)) {
            ServerWorldProbe1165.attach(event.getServer());
        }
    }
}
