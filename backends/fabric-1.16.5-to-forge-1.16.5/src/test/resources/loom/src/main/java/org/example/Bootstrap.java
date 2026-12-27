package org.example;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.registry.Registry;

public final class Bootstrap implements ModInitializer {
    private static final ItemGroup GROUP = FabricItemGroupBuilder.build(
            new Identifier("route_fixture", "tokens"), () -> new ItemStack(Items.DIAMOND));
    private int ticks;

    @Override
    public void onInitialize() {
        Registry.register(Registry.ITEM, new Identifier("route_fixture", "token"), new Item(new FabricItemSettings().group(GROUP)));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> System.out.println(server));
        ServerTickEvents.END_SERVER_TICK.register(server -> ticks++);
    }

    public static PacketByteBuf payload() {
        return PacketByteBufs.create();
    }

    public static void send(ServerPlayerEntity player, Identifier channel, PacketByteBuf data) {
        ServerPlayNetworking.send(player, channel, data);
    }
}
