package com.modporter.rules.forge189to1122

import java.nio.file.Path

/** Exact stock client resource identifier only, not texture-class initialization or a GPU migration. */
internal class ForgeTypedTextureAtlasFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, schema, profile, clientPin,
        explicitDescription = "Relocate the exact stock TextureMap block-atlas identifier" to
            "Old and target clients expose the same native ResourceLocation field descriptor and stock atlas key; renderer lifecycle is not migrated."
    ) {
    companion object {
        const val profile = "forge1122-typed-client-block-atlas-field-v1"
        private val schema = TypedRegistryFieldSchema(
            owner = "net.minecraft.client.renderer.texture.TextureMap",
            descriptorRoot = "net.minecraft.util.",
            fields = listOf(NativeRegistryField(
                "locationBlocksTexture", "LOCATION_BLOCKS_TEXTURE", "ResourceLocation",
                "field_110575_b", "minecraft:textures/atlas/blocks.png"
            ))
        )
    }
}
