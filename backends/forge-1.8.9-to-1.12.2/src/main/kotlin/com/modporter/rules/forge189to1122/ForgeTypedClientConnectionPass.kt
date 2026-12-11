package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedClientConnectionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, clientConnection, profile, ForgeTypedRegistryFieldPass.clientPin) {
    internal companion object {
        const val profile = "forge1122-typed-client-player-connection-v1"
        val clientConnection = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.entity.EntityPlayerSP",
            descriptorRoot = "",
            fields = listOf(NativeRegistryField("sendQueue", "connection",
                "net.minecraft.client.network.NetHandlerPlayClient", "field_71174_a", "")),
            access = NativeFieldAccess.INSTANCE_PUBLIC_FINAL
        )
    }
}
