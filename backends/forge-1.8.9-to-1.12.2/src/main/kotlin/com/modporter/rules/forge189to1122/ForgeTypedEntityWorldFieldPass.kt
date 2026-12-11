package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedEntityWorldFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, worldField, profile) {
    internal companion object {
        const val profile = "forge1122-typed-entity-world-field-v1"
        internal val worldField = TypedRegistryFieldSchema(
            owner = "net.minecraft.entity.Entity",
            descriptorRoot = "",
            fields = listOf(
                NativeRegistryField("worldObj", "world", "net.minecraft.world.World", "field_70170_p", "")
            ),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE
        )
    }
}
