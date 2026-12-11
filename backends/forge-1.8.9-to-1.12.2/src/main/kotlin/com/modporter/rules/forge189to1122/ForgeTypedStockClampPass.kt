package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedStockClampPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, explicitPlanner = ForgeTypedStockSqrt::prepareWithClamp,
        stagedOwner = "net.minecraft.util.math.MathHelper") {
    companion object {
        const val profile = "forge1122-typed-native-math-clamp-sqrt-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}
