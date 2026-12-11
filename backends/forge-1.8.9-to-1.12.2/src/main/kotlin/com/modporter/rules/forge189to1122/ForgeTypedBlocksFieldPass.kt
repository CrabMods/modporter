package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedBlocksFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedBlocksFieldPlanner.schema, profile) {
    companion object {
        const val profile = "forge1122-typed-block-fields-v1"
    }
}
