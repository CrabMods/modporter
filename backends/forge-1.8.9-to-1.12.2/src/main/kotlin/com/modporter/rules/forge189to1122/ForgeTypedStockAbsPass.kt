package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedStockAbsPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, targetAuthority,
        explicitPlanner = ForgeTypedStockSqrt::prepareAbsoluteAndTrigonometry,
        stagedOwner = "net.minecraft.util.math.MathHelper",
        explicitDescription = "Relocate exact native absolute-value and trigonometric MathHelper calls" to
            "Both pinned compilers verify the original descriptor and exact argument types.") {
    companion object {
        const val profile = "forge1122-typed-native-abs-trig-v1"
        private const val targetAuthority = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}
