package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedSystemTranslationPacketPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedServerConnectionPass.playerConnection, profile,
        "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1", construction = packet) {
    override val name = "Forge compiler-bound native system translation packet (opt-in)"

    companion object {
        const val profile = "forge1122-typed-native-system-translation-packet-v1"
        private val packet = TypedConstructionContract(
            oldOwner = "net.minecraft.network.play.server.S02PacketChat",
            targetOwner = "net.minecraft.network.play.server.SPacketChat",
            parameters = listOf("net.minecraft.util.IChatComponent"),
            connection = TypedConstructionContract.ConnectionConsumer(
                declaringType = "net.minecraft.network.NetHandlerPlayServer",
                methodName = "sendPacket",
                parameterType = "net.minecraft.network.Packet",
                receiverOwner = "net.minecraft.entity.player.EntityPlayerMP",
                oldReceiverField = "playerNetServerHandler",
                targetReceiverField = "connection"
            ),
            targetParameters = listOf("net.minecraft.util.text.ITextComponent"),
            systemTranslation = true
        )
    }
}
