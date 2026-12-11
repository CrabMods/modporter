package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedExperienceSyncPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedServerConnectionPass.playerConnection, profile,
        construction = experience) {
    internal companion object {
        const val profile = "forge1122-typed-stock-experience-construction-v1"
        internal val experience = TypedConstructionContract(
            oldOwner = "net.minecraft.network.play.server.S1FPacketSetExperience",
            targetOwner = "net.minecraft.network.play.server.SPacketSetExperience",
            parameters = listOf("float", "int", "int"),
            connection = TypedConstructionContract.ConnectionConsumer(
                declaringType = "net.minecraft.network.NetHandlerPlayServer",
                methodName = "sendPacket",
                parameterType = "net.minecraft.network.Packet",
                receiverOwner = "net.minecraft.entity.player.EntityPlayerMP",
                oldReceiverField = "playerNetServerHandler",
                targetReceiverField = "connection"
            )
        )
    }
}
