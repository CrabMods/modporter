package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedGuiButtonPositionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, buttonPositions, profile, ForgeTypedRegistryFieldPass.clientPin) {
    internal companion object {
        const val profile = "forge1122-typed-guibutton-position-v1"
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
