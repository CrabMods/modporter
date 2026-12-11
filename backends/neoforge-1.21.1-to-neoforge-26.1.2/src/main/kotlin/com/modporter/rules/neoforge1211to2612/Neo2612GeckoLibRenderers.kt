package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Retarget GeckoLib's entity renderer base and resource lookups that do not read a live entity. */
internal object Neo2612GeckoLibRenderers {
    private const val RENDERER = "software.bernie.geckolib.renderer.GeoEntityRenderer"
    private const val MODEL = "software.bernie.geckolib.model.GeoModel"
    private const val ENTITY_STATE = "net.minecraft.client.renderer.entity.state.EntityRenderState"
    private const val GEO_STATE = "com.geckolib.renderer.base.GeoRenderState"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val base = owner.extendedTypes.singleOrNull()
            if (base?.nameAsString == "GeoEntityRenderer" && qualifiedName(base) == RENDERER &&
                base.typeArguments.orElse(null)?.size == 1) {
                actions += {
                    val entity = base.typeArguments.orElseThrow().single()
                    check(base.replace(StaticJavaParser.parseClassOrInterfaceType(
                        "com.geckolib.renderer.GeoEntityRenderer<$entity, $ENTITY_STATE>"
                    )))
                }
            }
            val modelMethods = owner.methods.filter { it.nameAsString in setOf("getModelResource", "getTextureResource", "getAnimationResource") }
            if (modelMethods.isEmpty()) continue
            val modelArgument = runCatching {
                owner.resolve().allAncestors.singleOrNull { it.qualifiedName == MODEL }?.typeParametersValues()?.singleOrNull()
            }.getOrNull() ?: continue
            modelMethods.mapNotNullTo(actions) { method -> resourceMethod(method, modelArgument.describe()) }
        }
        if (actions.isEmpty()) return actions
        actions += {
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope == "GeoEntityRenderer" }) {
                unit.imports.removeIf { it.nameAsString == RENDERER && !it.isStatic && !it.isAsterisk }
            }
        }
        return actions
    }

    private fun resourceMethod(method: MethodDeclaration, modelArgument: String): (() -> Unit)? {
        if (method.isStatic || !method.isPublic || method.typeParameters.isNotEmpty() ||
            method.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") } ||
            qualifiedName(method.type as? ClassOrInterfaceType) != "net.minecraft.resources.ResourceLocation") return null
        val param = method.parameters.singleOrNull() ?: return null
        if (runCatching { param.type.resolve().describe() }.getOrNull() != modelArgument) return null
        val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        if (ret.expression.isEmpty) return null
        val animation = method.nameAsString == "getAnimationResource"
        if (!animation && ret.findAll(NameExpr::class.java).any { it.nameAsString == param.nameAsString }) return null
        return {
            if (!animation) param.setType(GEO_STATE)
            when (method.nameAsString) {
                "getModelResource" -> migratePath(ret, "geo/", ".geo.json", param.nameAsString)
                "getAnimationResource" -> migratePath(ret, "animations/", ".animation.json", param.nameAsString)
                else -> Unit
            }
        }
    }

    private fun migratePath(ret: ReturnStmt, prefix: String, suffix: String, parameter: String) {
        val name = if (parameter == "modporterPath") "modporterPathValue" else "modporterPath"
        // GeckoLib 5 indexes model and animation assets by the path relative to its folder, without the JSON suffix.
        val strip = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
            "$name -> $name.startsWith(\"$prefix\") && $name.endsWith(\"$suffix\") " +
                "? $name.substring(\"$prefix\".length(), $name.length() - \"$suffix\".length()) : $name"
        )
        ret.setExpression(MethodCallExpr(ret.expression.orElseThrow().clone(), "withPath").addArgument(strip))
    }

    private fun qualifiedName(type: ClassOrInterfaceType?): String? =
        runCatching { type?.resolve()?.asReferenceType()?.qualifiedName }.getOrNull()
}
