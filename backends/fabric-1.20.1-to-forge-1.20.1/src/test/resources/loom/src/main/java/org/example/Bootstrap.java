package org.example;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

public final class Bootstrap implements ModInitializer {
    private int ticks;

    @Override
    public void onInitialize() {
        Registry.register(BuiltInRegistries.ITEM, new ResourceLocation("route_fixture", "token"), new Item(new Item.Properties()));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> System.out.println(server.getPort()));
        ServerTickEvents.END_SERVER_TICK.register(server -> ticks++);
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.INGREDIENTS).register(entries -> entries.accept(Items.STICK));
    }

    public static FriendlyByteBuf payload() {
        return PacketByteBufs.create();
    }

    public static void send(ServerPlayer player, ResourceLocation channel, FriendlyByteBuf data) {
        ServerPlayNetworking.send(player, channel, data);
    }
}
