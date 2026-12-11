package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedItemsEntityWorldUnionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, ForgeVanillaItemsFields.schema, profile,
        fields = listOf(ForgeVanillaItemsFields.schema, ForgeTypedEntityWorldFieldPass.worldField),
        explicitDescription = "Migrate the exact Items fields and Entity world storage together" to
            "Both stock owners, field descriptors and staged source spans are verified against the pinned SDKs in one atomic Java edit."
    ) {
    companion object {
        const val profile = "forge1122-typed-items-entity-world-field-union-v1"
    }
}
