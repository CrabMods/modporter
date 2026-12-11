package com.modporter.rules.forge189to1122

import java.nio.file.Path

/** Keep three exact vanilla owner changes in the same verified source transaction. */
internal class ForgeTypedItemsBlocksWorldFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, blockSchema, profile,
        fields = listOf(blockSchema, ForgeVanillaItemsFields.schema, ForgeTypedEntityWorldFieldPass.worldField),
        explicitDescription = "Migrate exact native Items, Blocks and Entity world fields in one source unit" to
            "All stock owners, stable field descriptors and staged spans are attributed against both pinned SDKs in one atomic Java edit."
    ) {
    companion object {
        const val profile = "forge1122-typed-items-blocks-entity-world-field-union-v1"
        private val prior = ForgeTypedItemsBlocksFieldUnionPass.blockSchema
        private val blockSchema = prior.copy(fields = prior.fields +
            NativeRegistryField("wool", "WOOL", "Block", "field_150325_L", "wool"))
    }
}
