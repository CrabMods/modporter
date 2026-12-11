package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedGuiScreenFontPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, screenFont, profile, clientPin) {
    internal companion object {
        const val profile = "forge1122-typed-guiscreen-font-v1"
        val screenFont = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.gui.GuiScreen",
            descriptorRoot = "",
            fields = listOf(NativeRegistryField("fontRendererObj", "fontRenderer",
                "net.minecraft.client.gui.FontRenderer", "field_146289_q", "")),
            access = NativeFieldAccess.INSTANCE_PROTECTED_MUTABLE
        )
    }
}
