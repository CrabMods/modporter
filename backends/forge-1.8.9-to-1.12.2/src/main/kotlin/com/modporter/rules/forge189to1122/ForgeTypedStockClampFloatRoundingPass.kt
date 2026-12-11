package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedStockClampFloatRoundingPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
        explicitPlanner = ForgeTypedStockSqrt::prepareIntClampAndFloatRounding,
        stagedOwner = "net.minecraft.util.math.MathHelper",
        explicitDescription = "Relocate exact stock int clamp and float floor/ceil together" to
            "Original and final native compiler bindings, surrounding arithmetic and evaluation order are retained without inserted casts.") {
    companion object {
        const val profile = "forge1122-typed-native-math-int-clamp-float-round-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}
