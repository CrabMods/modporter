package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Route legacy shared tint views to common reads, light views, or client rendering views. */
internal class Neo2612LegacyTintViews(private val enabled: Boolean = true) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE }
            ?: return emptyList()
        if (isOwnedBySpecializedContract(owner, unit)) return emptyList()

        val implementsView = owner.implementedTypes.any { it.nameAsString == SIMPLE }
        val delegatingShade = if (implementsView) findDelegatingShade(owner) else null
        val target = classifyTarget(owner, unit, implementsView) ?: return emptyList()

        val references = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == SIMPLE && (it.scope.isEmpty || it.toString() == SOURCE)
        }
        return listOf({
            for (reference in references.filter { it.findCompilationUnit().orElse(null) === unit }) {
                if (reference.scope.isPresent || target.substringAfterLast('.') != SIMPLE) {
                    check(reference.replace(StaticJavaParser.parseClassOrInterfaceType(target)))
                }
            }
            if (imported.findCompilationUnit().orElse(null) === unit) {
                if (target.substringAfterLast('.') == SIMPLE && unit.imports.none { it !== imported && it.nameAsString == target }) {
                    imported.setName(target)
                } else {
                    imported.remove()
                }
            }
            if (delegatingShade != null) {
                val (shade, delegateField) = delegatingShade
                shade.setName("cardinalLighting")
                shade.setType("net.minecraft.world.level.CardinalLighting")
                shade.parameters.clear()
                shade.setBody(StaticJavaParser.parseBlock("{ return $delegateField.cardinalLighting(); }"))
            }
        })
    }

    private fun isOwnedBySpecializedContract(owner: ClassOrInterfaceDeclaration, unit: CompilationUnit): Boolean {
        val resolved = runCatching { owner.resolve() }.getOrNull()
        val ancestors = resolved?.let { runCatching { it.allAncestors.map { a -> a.qualifiedName }.toSet() }.getOrNull() }.orEmpty()
        if (ancestors.any { it in SPECIALIZED_OWNERS }) return true
        // CopycatBlock family handles its own connectivity views in Neo2612CopycatAppearance.
        if (owner.getMethodsByName("isIgnoredConnectivitySide").isNotEmpty() &&
            owner.getMethodsByName("canConnectTexturesToward").isNotEmpty()
        ) return true
        // Pure getModelData baked models with no non-modelData helper references are handled by Neo2612BakedModels.
        if (owner.getMethodsByName("getModelData").isNotEmpty() &&
            !owner.implementedTypes.any { it.nameAsString == SIMPLE } &&
            owner.extendedTypes.none { it.nameAsString.endsWith("CTBehaviour") || it.nameAsString.endsWith("Model") || it.nameAsString == "ConnectedTextureBehaviour" } &&
            unit.imports.none { it.nameAsString.contains("ConnectedTexture") || it.nameAsString.contains("CTBehaviour") }
        ) return true
        // Fluid color / block color lookups handled by Neo2612BatchA13Contracts / Neo2612BlockColors.
        if (unit.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "getColor" && it.scope.orElse(null)?.toString()?.contains("BlockColors") == true
            }
        ) return true
        return false
    }

    private fun findDelegatingShade(owner: ClassOrInterfaceDeclaration) =
        owner.getMethodsByName("getShade").singleOrNull()?.let { method ->
            if (method.parameters.size != 2) return@let null
            val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return@let null
            val call = ret.expression.orElse(null) as? MethodCallExpr ?: return@let null
            val delegate = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return@let null
            if (call.nameAsString != "getShade" || call.arguments.size != 2 ||
                call.getArgument(0).toString() != method.getParameter(0).nameAsString ||
                call.getArgument(1).toString() != method.getParameter(1).nameAsString
            ) return@let null
            method to delegate
        }

    private fun classifyTarget(
        owner: ClassOrInterfaceDeclaration,
        unit: CompilationUnit,
        implementsView: Boolean
    ): String? {
        if (implementsView) return CLIENT_VIEW
        if (owner.getMethodsByName("shouldDisplayFluidOverlay").isNotEmpty()) return LIGHT_VIEW

        val usesClientRendering = owner.extendedTypes.any {
            val n = it.nameAsString
            n.endsWith("Model") || n.endsWith("CTBehaviour") || n == "ConnectedTextureBehaviour" ||
                n.endsWith("Visual") || n == "BakedModelWrapperWithData"
        } || owner.implementedTypes.any {
            val n = it.nameAsString
            n.endsWith("Model") || n.endsWith("CTBehaviour") || n.endsWith("Visual")
        } || unit.imports.any {
            val n = it.nameAsString
            n.startsWith("net.minecraft.client.renderer.") ||
                n.startsWith("dev.engine_room.flywheel.") ||
                n.contains("ConnectedTexture") ||
                n.contains("CTBehaviour") ||
                n.endsWith(".ModelData")
        } || owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString in setOf("getShade", "getBlockTint", "cardinalLighting", "getModelData", "useLevelLight")
        }
        if (usesClientRendering) return CLIENT_VIEW

        val usesLightView = owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString in LIGHT_METHODS
        } || owner.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any {
            it.type.asString().substringAfterLast('.') == SIMPLE
        }
        return if (usesLightView) LIGHT_VIEW else COMMON_VIEW
    }

    private companion object {
        const val SOURCE = "net.minecraft.world.level.BlockAndTintGetter"
        const val SIMPLE = "BlockAndTintGetter"
        const val COMMON_VIEW = "net.minecraft.world.level.BlockGetter"
        const val LIGHT_VIEW = "net.minecraft.world.level.BlockAndLightGetter"
        const val CLIENT_VIEW = "net.minecraft.client.renderer.block.BlockAndTintGetter"
        val LIGHT_METHODS = setOf("getBrightness", "getRawBrightness", "getLightEngine", "canSeeSky")
        val SPECIALIZED_OWNERS = setOf(
            "net.neoforged.neoforge.fluids.FluidType",
            "net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions",
            "net.minecraft.client.color.block.BlockColor"
        )
    }
}
