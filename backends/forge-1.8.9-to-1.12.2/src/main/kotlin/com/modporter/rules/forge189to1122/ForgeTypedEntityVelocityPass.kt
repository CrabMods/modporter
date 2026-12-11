package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedEntityVelocityPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedServerConnectionPass.playerConnection, profile,
        construction = velocity) {
    internal companion object {
        const val profile = "forge1122-typed-stock-entity-velocity-v1"
        private val receiver = ForgeTypedServerConnectionPass.playerConnection
        private val field = receiver.fields.single()
        private val velocity = TypedConstructionContract(
            oldOwner = "net.minecraft.network.play.server.S12PacketEntityVelocity",
            targetOwner = "net.minecraft.network.play.server.SPacketEntityVelocity",
            parameters = listOf("net.minecraft.entity.Entity"),
            connection = TypedConstructionContract.ConnectionConsumer(
                declaringType = field.descriptorType,
                methodName = "sendPacket",
                parameterType = "net.minecraft.network.Packet",
                receiverOwner = receiver.owner,
                oldReceiverField = field.old,
                targetReceiverField = field.target
            )
        )
    }
}
