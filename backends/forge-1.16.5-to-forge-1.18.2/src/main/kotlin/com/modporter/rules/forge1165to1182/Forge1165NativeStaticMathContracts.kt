package com.modporter.rules.forge1165to1182

import javax.lang.model.type.TypeKind

/** Exact primitive JVM contracts established against independently pinned old and target native APIs. */
internal object Forge1165NativeStaticMathContracts {
    const val sourceOwner = "net.minecraft.util.math.MathHelper"
    const val targetOwner = "net.minecraft.util.Mth"

    data class Signature(
        val name:String, val arguments:List<TypeKind>, val result:TypeKind, val jdkRandomFirst:Boolean=false,
    ) {
        val arity: Int get() = arguments.size + if (jdkRandomFirst) 1 else 0
        private fun code(kind:TypeKind):String = when(kind) {
            TypeKind.INT -> "I"
            TypeKind.LONG -> "J"
            TypeKind.FLOAT -> "F"
            TypeKind.DOUBLE -> "D"
            else -> error("Unproven primitive math signature: $kind")
        }
        fun descriptor():String = arguments.joinToString("", if (jdkRandomFirst) "(Ljava/util/Random;" else "(", ")") { code(it) } + code(result)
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
    val randomRanges = setOf(
        Signature("nextInt",listOf(TypeKind.INT,TypeKind.INT),TypeKind.INT,jdkRandomFirst=true),
        Signature("nextFloat",listOf(TypeKind.FLOAT,TypeKind.FLOAT),TypeKind.FLOAT,jdkRandomFirst=true),
        Signature("nextDouble",listOf(TypeKind.DOUBLE,TypeKind.DOUBLE),TypeKind.DOUBLE,jdkRandomFirst=true),
    )
    // Independently verified native double-only terrain interpolation. Do not add to prior profiles.
    val interpolation = setOf(
        Signature("clampedLerp",List(3) { TypeKind.DOUBLE },TypeKind.DOUBLE),
        Signature("lerp2",List(6) { TypeKind.DOUBLE },TypeKind.DOUBLE),
        Signature("lerp3",List(11) { TypeKind.DOUBLE },TypeKind.DOUBLE),
    )
    data class RenamedSignature(val source:Signature,val target:Signature)
    val hsvToRgb = RenamedSignature(
        Signature("hsvToRGB",List(3) { TypeKind.FLOAT },TypeKind.INT),
        Signature("hsvToRgb",List(3) { TypeKind.FLOAT },TypeKind.INT),
    )

    val floatClamp=clamp.single { it.result==TypeKind.FLOAT }
    val hsvPipeline=setOf(hsvToRgb.source,floatClamp)

    val doubleClamp=clamp.single { it.result==TypeKind.DOUBLE }
    // Existing witnessed exact contracts, plus independently checked native sqrt(F)F and fastInvSqrt(D)D.
    val terrain = interpolation.filter { it.name!="lerp2" }.toSet() + setOf(
        doubleClamp,
        Signature("lerp",List(3) { TypeKind.DOUBLE },TypeKind.DOUBLE),
        Signature("sqrt",listOf(TypeKind.FLOAT),TypeKind.FLOAT),
        Signature("fastInvSqrt",listOf(TypeKind.DOUBLE),TypeKind.DOUBLE),
    )

    val scalars = angles + clamp + trigonometry + randomRanges + floating.flatMap {
        listOf(
            Signature("floor",listOf(it),TypeKind.INT),
            Signature("ceil",listOf(it),TypeKind.INT),
            Signature("lerp",List(3) { _->it },it),
            Signature("frac",listOf(it),it),
        )
    }
}
