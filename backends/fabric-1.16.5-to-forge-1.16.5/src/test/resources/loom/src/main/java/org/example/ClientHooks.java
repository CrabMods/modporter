package org.example;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.text.LiteralText;
import net.minecraft.util.Identifier;

public final class ClientHooks implements ClientModInitializer {
    private int frames;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.START_CLIENT_TICK.register(client -> frames++);
        ItemTooltipCallback.EVENT.register((stack, context, lines) -> lines.add(new LiteralText("Extra line")));
        KeyBindingHelper.registerKeyBinding(new KeyBinding("key.route_fixture.action", 71, "key.categories.misc"));
    }

    public static void send(Identifier channel, PacketByteBuf data) {
        ClientPlayNetworking.send(channel, data);
    }
}
