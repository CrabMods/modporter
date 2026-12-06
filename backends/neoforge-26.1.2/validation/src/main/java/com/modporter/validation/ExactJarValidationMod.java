package com.modporter.validation;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.common.Mod;
import net.neoforged.bus.api.IEventBus;
import org.slf4j.Logger;

@Mod(ExactJarValidationMod.MOD_ID)
public final class ExactJarValidationMod {
    public static final String MOD_ID = "exact_jar_validation";
    public static final Logger LOGGER = LogUtils.getLogger();

    public ExactJarValidationMod(IEventBus modBus) {
        if ("gametest".equals(System.getProperty("exactJarValidation.lane"))) {
            GameTestValidationHarness.register(modBus);
        }
        LOGGER.info("[ExactJarValidation] Harness loaded");
    }
}

