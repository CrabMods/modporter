package org.example;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.vertex.PoseStack;

@Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class Display {
    private static float delta;
    private static int frames;

    @SubscribeEvent
    public static void render(RenderGuiEvent.Post e) {
        PoseStack matrices = e.getPoseStack();
        delta = e.getPartialTick();
    }

    @SubscribeEvent
    public static void tip(ItemTooltipEvent e) {
        e.getToolTip().add(Component.literal("Lamp"));
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent e) {
        if (e.phase == TickEvent.Phase.START) { frames++; }
    }
}
