package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedStockTrigPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, explicitPlanner = ForgeTypedStockSqrt::prepareWithTrigonometry,
        stagedOwner = "net.minecraft.util.math.MathHelper") {
    companion object {
        const val profile = "forge1122-typed-native-math-trig-sqrt-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}
