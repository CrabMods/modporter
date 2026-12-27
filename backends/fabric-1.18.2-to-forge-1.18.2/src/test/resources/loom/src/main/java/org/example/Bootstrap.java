package org.example;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Registry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

public final class Bootstrap implements ModInitializer {
    private static final CreativeModeTab GROUP = FabricItemGroupBuilder.build(
            new ResourceLocation("route_fixture", "gadgets"), () -> new ItemStack(Items.STICK));
    private int ticks;

    @Override
    public void onInitialize() {
        Registry.register(Registry.ITEM, new ResourceLocation("route_fixture", "token"), new Item(new Item.Properties().tab(GROUP)));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> System.out.println(server.getPort()));
        ServerTickEvents.END_SERVER_TICK.register(server -> ticks++);
    }

    public static FriendlyByteBuf payload() {
        return PacketByteBufs.create();
    }

    public static void send(ServerPlayer player, ResourceLocation channel, FriendlyByteBuf data) {
        ServerPlayNetworking.send(player, channel, data);
    }
}
