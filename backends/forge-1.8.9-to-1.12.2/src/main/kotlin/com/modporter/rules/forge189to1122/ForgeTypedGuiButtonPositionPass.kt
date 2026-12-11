package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedGuiButtonPositionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, buttonPositions, profile, clientSdkSha256) {
    internal companion object {
        const val profile = "forge1122-typed-guibutton-position-v1"
        private const val clientSdkSha256 = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private val buttonPositions = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.gui.GuiButton",
            descriptorRoot = "",
            fields = listOf(
                NativeRegistryField("xPosition", "x", "int", "field_146128_h", ""),
                NativeRegistryField("yPosition", "y", "int", "field_146129_i", "")
            ),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE,
            heldOverrides = listOf(HeldNativeOverride("drawButton", listOf("net.minecraft.client.Minecraft", "int", "int"), "void"))
        )
    }
}
