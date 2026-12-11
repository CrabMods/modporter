package com.modporter.rules.forge1165to1182

import javax.lang.model.type.TypeKind

/** Exact primitive JVM contracts established against independently pinned old and target native APIs. */
internal object Forge1165NativeStaticMathContracts {
    const val sourceOwner = "net.minecraft.util.math.MathHelper"
    const val targetOwner = "net.minecraft.util.Mth"

    data class Signature(val name:String,val arguments:List<TypeKind>,val result:TypeKind) {
        private fun code(kind:TypeKind):String = when(kind) {
            TypeKind.INT -> "I"
            TypeKind.LONG -> "J"
            TypeKind.FLOAT -> "F"
            TypeKind.DOUBLE -> "D"
            else -> error("Unproven primitive math signature: $kind")
        }
        fun descriptor():String = arguments.joinToString("", "(", ")") { code(it) } + code(result)
    }

    private val floating = listOf(TypeKind.FLOAT,TypeKind.DOUBLE)
    val angles = (listOf(TypeKind.INT)+floating).map { Signature("wrapDegrees",listOf(it),it) }.toSet()
    val clamp = (listOf(TypeKind.INT,TypeKind.LONG)+floating).map { Signature("clamp",List(3) { _->it },it) }.toSet()
    // Existing default routes remain restricted to their former pack capability.
    val legacyDefault = clamp.filter { it.result!=TypeKind.LONG }
    val trigonometry = setOf(
        Signature("sin",listOf(TypeKind.FLOAT),TypeKind.FLOAT),
        Signature("cos",listOf(TypeKind.FLOAT),TypeKind.FLOAT),
        Signature("abs",listOf(TypeKind.INT),TypeKind.INT),
    )
    val scalarHolds = mapOf(
        Signature("sqrt",listOf(TypeKind.DOUBLE),TypeKind.FLOAT) to
            "Native sqrt(double):float has no same-signature target; float narrowing changes results",
        Signature("abs",listOf(TypeKind.FLOAT),TypeKind.FLOAT) to
            "Native abs(float) raw-bit equivalence is not established across the pinned JVMs",
    )
    val scalars = angles + clamp + trigonometry + floating.flatMap {
        listOf(
            Signature("floor",listOf(it),TypeKind.INT),
            Signature("ceil",listOf(it),TypeKind.INT),
            Signature("lerp",List(3) { _->it },it),
            Signature("frac",listOf(it),it),
        )
    }
}
