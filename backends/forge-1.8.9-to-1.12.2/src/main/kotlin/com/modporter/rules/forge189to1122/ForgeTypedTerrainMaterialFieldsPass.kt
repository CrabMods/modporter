package com.modporter.rules.forge189to1122

import java.nio.file.Path

/** Prove only the named material fields, without touching how an expression obtains its material. */
internal class ForgeTypedTerrainMaterialFieldsPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, material, profile,
    explicitDescription = "Preserve exact native terrain material singleton selections" to
        "Both compilers bind these Material fields; the producer, comparison and short-circuit expressions are unchanged."
) {
    companion object {
        const val profile = "forge1122-typed-terrain-material-fields-v1"
        private const val owner = "net.minecraft.block.material.Material"
        private val material = TypedRegistryFieldSchema(owner, "", listOf(
            NativeRegistryField("leaves", "LEAVES", owner, "field_151584_j", ""),
            NativeRegistryField("wood", "WOOD", owner, "field_151575_d", ""),
            NativeRegistryField("gourd", "GOURD", owner, "field_151572_C", ""),
            NativeRegistryField("ice", "ICE", owner, "field_151588_w", "")
        ))
    }
}
