package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedBlockUpdatePacketPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedServerConnectionPass.playerConnection, profile,
        "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1", construction = packet) {
    override val name = "Forge compiler-bound direct block update packet (opt-in)"

    companion object {
        const val profile = "forge1122-typed-stock-block-update-construction-v1"
        private const val world = "net.minecraft.world.World"
        private const val oldPos = "net.minecraft.util.BlockPos"
        private const val newPos = "net.minecraft.util.math.BlockPos"
        private val packet = TypedConstructionContract(
            oldOwner = "net.minecraft.network.play.server.S23PacketBlockChange",
            targetOwner = "net.minecraft.network.play.server.SPacketBlockChange",
            parameters = listOf(world,oldPos),
            connection = TypedConstructionContract.ConnectionConsumer(
                declaringType = "net.minecraft.network.NetHandlerPlayServer",
                methodName = "sendPacket",
                parameterType = "net.minecraft.network.Packet",
                receiverOwner = "net.minecraft.entity.player.EntityPlayerMP",
                oldReceiverField = "playerNetServerHandler",
                targetReceiverField = "connection"
            ),
            targetParameters = listOf(world,newPos),
            blockPosition = TypedConstructionContract.BlockPosition(oldPos,newPos)
        )
    }
}
