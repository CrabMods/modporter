package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedMinecraftClientFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, clientReferences, profile, ForgeTypedRegistryFieldPass.clientPin) {
    internal companion object {
        const val profile = "forge1122-typed-minecraft-client-fields-v1"
        private val clientReferences = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.Minecraft",
            descriptorRoot = "",
            fields = listOf(
                NativeRegistryField("thePlayer", "player", "net.minecraft.client.entity.EntityPlayerSP", "field_71439_g", ""),
                NativeRegistryField("theWorld", "world", "net.minecraft.client.multiplayer.WorldClient", "field_71441_e", "")
            ),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE
        )
    }
}
