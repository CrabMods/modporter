package org.example;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraft.util.text.StringTextComponent;

@Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class Display {
    private static int frames;

    @SubscribeEvent
    public static void tip(ItemTooltipEvent e) {
        e.getToolTip().add(new StringTextComponent("Lamp"));
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent e) {
        if (e.phase == TickEvent.Phase.START) {
            while (Keys.KEY.isPressed()) { frames++; }
            if (Keys.KEY.isKeyDown()) { frames++; }
        }
    }
}
