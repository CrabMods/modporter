package org.example;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.ClientRegistry;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class Keys {
    private static final KeyMapping KEY = new KeyMapping("key.lamp", 76, "category.lamp");

    @SubscribeEvent
    public static void keys(FMLClientSetupEvent e) {
        ClientRegistry.registerKeyBinding(KEY);
    }
}
