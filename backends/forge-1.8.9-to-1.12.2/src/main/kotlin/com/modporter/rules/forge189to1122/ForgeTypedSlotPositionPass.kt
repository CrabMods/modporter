package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedSlotPositionPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, slotPositions, profile) {
    internal companion object {
        const val profile = "forge1122-typed-slot-position-v1"
        private val slotPositions = TypedRegistryFieldSchema(
            owner = "net.minecraft.inventory.Slot",
            descriptorRoot = "",
            fields = listOf(
                NativeRegistryField("xDisplayPosition", "xPos", "int", "field_75223_e", ""),
                NativeRegistryField("yDisplayPosition", "yPos", "int", "field_75221_f", "")
            ),
            access = NativeFieldAccess.INSTANCE_PUBLIC_MUTABLE
        )
    }
}
