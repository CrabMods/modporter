package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedServerConnectionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, playerConnection, profile) {
    internal companion object {
        const val profile = "forge1122-typed-server-player-connection-v1"
        private val playerConnection = TypedRegistryFieldSchema(
            owner = "net.minecraft.entity.player.EntityPlayerMP",
            descriptorRoot = "",
            fields = listOf(NativeRegistryField("playerNetServerHandler", "connection",
                "net.minecraft.network.NetHandlerPlayServer", "field_71135_a", "")),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE
        )
    }
}
