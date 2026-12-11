package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedClientFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schemas.first(), profile, clientPin, schemas, previewOnly = true) {
    companion object {
        const val profile = "forge1122-typed-client-field-union-preview-v1"
    }
}

internal class ForgeTypedSingleUnitClientFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schemas.first(), profile, clientPin, schemas) {
    override val name = "Forge exact single-unit client field union (opt-in)"

    companion object {
        const val profile = "forge1122-typed-client-field-union-single-unit-v1"
    }
}

private val schemas = listOf(
    ForgeTypedMinecraftClientFieldPass.clientReferences,
    ForgeTypedGuiButtonPositionPass.buttonPositions,
    ForgeTypedSlotPositionPass.slotPositions
)


internal class ForgeTypedSingleUnitClientFontFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, fontSchemas.first(), profile, clientPin, fontSchemas) {
    override val name = "Forge exact single-unit client field and font union (opt-in)"

    companion object {
        const val profile = "forge1122-typed-client-field-font-union-single-unit-v1"
    }
}

private val fontSchemas = schemas.map { schema ->
    val font = ForgeTypedMinecraftFontPass.fontSlot
    if (schema.owner != font.owner) schema else {
        require(schema.descriptorRoot == font.descriptorRoot && schema.access == font.access &&
            schema.held == font.held && schema.heldOverrides == font.heldOverrides)
        schema.copy(fields = schema.fields + font.fields)
    }
} + ForgeTypedGuiScreenFontPass.screenFont
