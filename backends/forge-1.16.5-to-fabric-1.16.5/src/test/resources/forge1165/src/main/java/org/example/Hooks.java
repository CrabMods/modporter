package org.example;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.server.FMLServerStartedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraft.command.Commands;

@Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class Hooks {
    private static int ticks;
    private static Object last;
    private static final String TEXT = "e.getPlayer()";

    @SubscribeEvent
    public static void started(FMLServerStartedEvent e) {
        last = e.getServer();
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent e) {
        if (e.phase == TickEvent.Phase.END) { ticks++; }
    }

    @SubscribeEvent
    public static void click(PlayerInteractEvent.RightClickBlock e) {
        last = e.getPlayer();
    }

    @SubscribeEvent
    public static void use(PlayerInteractEvent.RightClickItem e) {
        last = e.getItemStack();
    }

    @SubscribeEvent
    public static void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("lamp").executes(ctx -> ticks));
    }
}
