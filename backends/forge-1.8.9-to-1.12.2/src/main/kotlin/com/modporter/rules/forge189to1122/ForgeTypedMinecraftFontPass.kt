package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedMinecraftFontPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, fontSlot, profile, clientPin) {
    companion object {
        const val profile = "forge1122-typed-minecraft-font-field-v1"
        internal val fontSlot = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.Minecraft",
            descriptorRoot = "",
            fields = listOf(NativeRegistryField(
                "fontRendererObj", "fontRenderer", "net.minecraft.client.gui.FontRenderer", "field_71466_p", "")),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE
        )
    }
}
