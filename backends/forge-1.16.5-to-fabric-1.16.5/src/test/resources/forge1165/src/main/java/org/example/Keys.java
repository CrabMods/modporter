package org.example;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;

@Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class Keys {
    public static final KeyBinding KEY = new KeyBinding("key.lamp", 76, "category.lamp");

    @SubscribeEvent
    public static void keys(FMLClientSetupEvent e) {
        ClientRegistry.registerKeyBinding(KEY);
    }
}
