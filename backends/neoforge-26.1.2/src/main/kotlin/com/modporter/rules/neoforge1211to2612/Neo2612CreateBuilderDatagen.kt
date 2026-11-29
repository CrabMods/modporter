package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr

/** Preserve the registered texture identifiers and tablecloth criterion in the pinned Create builders. */
internal object Neo2612CreateBuilderDatagen {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse("") != "com.simibubi.create.foundation.data.BuilderTransformers") return emptyList()
        val textures = owner.getMethodsByName("layeredCasing").single().findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getOriginalResourceLocation" && it.arguments.isEmpty()
        }
        require(textures.map { it.scope.orElseThrow().toString() } == listOf("ct.get()", "ct2.get()"))
        val criterion = owner.getMethodsByName("tableCloth").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "has" && it.scope.orElse(null)?.toString() == "RegistrateRecipeProvider" &&
                it.arguments.map(Any::toString) == listOf("c.get()")
        }
        val callback = criterion.findAncestor(LambdaExpr::class.java).orElseThrow()
        require(callback.parameters.map { it.nameAsString } == listOf("c", "p") &&
            (callback.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString == "recipe")
        return listOf {
            textures.forEach { it.setName("getOriginalIdentifier") }
            val replacement = StaticJavaParser.parseExpression<MethodCallExpr>(
                "net.minecraft.advancements.criterion.InventoryChangeTrigger.TriggerInstance.hasItems(" +
                    "net.minecraft.advancements.criterion.ItemPredicate.Builder.item().of(" +
                    "p.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), null))"
            )
            replacement.getArgument(0).asMethodCallExpr().setArgument(1, criterion.getArgument(0).clone())
            check(criterion.replace(replacement))
            unit.imports.removeIf { it.nameAsString == "com.tterrag.registrate.providers.RegistrateRecipeProvider" }
        }
    }
}
