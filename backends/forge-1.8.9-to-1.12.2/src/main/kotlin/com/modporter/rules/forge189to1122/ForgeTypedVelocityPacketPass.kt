package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedVelocityPacketPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedServerConnectionPass.playerConnection, profile,
        "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1", construction = packet) {
    override val name = "Forge compiler-bound direct entity-velocity packet (opt-in)"

    companion object {
        const val profile = "forge1122-typed-stock-entity-velocity-packet-v1"
        private val packet = TypedConstructionContract(
            oldOwner = "net.minecraft.network.play.server.S12PacketEntityVelocity",
            targetOwner = "net.minecraft.network.play.server.SPacketEntityVelocity",
            parameters = listOf("net.minecraft.entity.Entity"),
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
