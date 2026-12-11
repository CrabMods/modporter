package com.modporter.rules.forge189to1122

import java.nio.file.Path

/** Keep two exact vanilla owner changes in the same verified source transaction. */
internal class ForgeTypedItemsBlocksFieldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, blockSchema, profile,
        fields = listOf(blockSchema, ForgeVanillaItemsFields.schema),
        explicitDescription = "Migrate exact native Items and Blocks fields in one source unit" to
            "Both stock owners, stable field descriptors and staged spans were attributed against pinned SDKs in one Java cohort."
    ) {
    companion object {
        const val profile = "forge1122-typed-items-blocks-field-union-v1"
        private val existingBlocks = ForgeTypedBlocksFieldPlanner.schema
        internal val blockSchema = existingBlocks.copy(fields = existingBlocks.fields + listOf(
            NativeRegistryField("planks", "PLANKS", "Block", "field_150344_f", "planks"),
            NativeRegistryField("leaves", "LEAVES", "BlockLeaves", "field_150362_t", "leaves"),
            NativeRegistryField("chest", "CHEST", "BlockChest", "field_150486_ae", "chest"),
            NativeRegistryField("ender_chest", "ENDER_CHEST", "Block", "field_150477_bB", "ender_chest"),
            NativeRegistryField("glass", "GLASS", "Block", "field_150359_w", "glass")
        ))
    }
}
