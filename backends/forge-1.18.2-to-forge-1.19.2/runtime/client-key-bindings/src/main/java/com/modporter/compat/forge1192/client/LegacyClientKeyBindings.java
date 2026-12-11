package com.modporter.compat.forge1192.client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.apache.commons.lang3.ArrayUtils;

/**
 * Shared client-only compatibility entry point for the historical Forge call.
 * Call from the same old lifecycle position; it deliberately does not post an event.
 */
public final class LegacyClientKeyBindings {
    private LegacyClientKeyBindings() {}

    public static synchronized void registerKeyBinding(KeyMapping binding) {
        Minecraft.getInstance().options.keyMappings =
            ArrayUtils.add(Minecraft.getInstance().options.keyMappings, binding);
    }
}
