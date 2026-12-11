package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedClientFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schemas.first(), profile, clientPin, schemas, previewOnly = true) {
    internal companion object {
        const val profile = "forge1122-typed-client-field-union-preview-v1"
        private val schemas = listOf(
            ForgeTypedMinecraftClientFieldPass.clientReferences,
            ForgeTypedGuiButtonPositionPass.buttonPositions,
            ForgeTypedSlotPositionPass.slotPositions
        )
    }
}
