package org.example;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.resources.ResourceLocation;

public final class ClientHooks implements ClientModInitializer {
    private int frames;

    @Override
    public void onInitializeClient() {
        KeyBindingHelper.registerKeyBinding(new KeyMapping("key.example.test", 71, "key.categories.misc"));
        ClientTickEvents.START_CLIENT_TICK.register(client -> frames++);
        ItemTooltipCallback.EVENT.register((stack, context, lines) -> lines.add(new TextComponent("Extra line")));
    }

    public static void send(ResourceLocation channel, FriendlyByteBuf data) {
        ClientPlayNetworking.send(channel, data);
    }
}
