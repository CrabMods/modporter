// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Transports coherent 1.21.1 `FoodProperties` value-facade / expansion classes (classes exposing BOTH 6-arg
 * `new FoodProperties(...)` construction AND 1.21.1 read accessors `eatSeconds()`/`usingConvertsTo()`/`effects()`,
 * plus any paired `FoodProperties.Builder` facade with `new FoodProperties.Builder()` + `build()`, and project-wide
 * `FoodProperties.PossibleEffect` factories/signatures when activated) through `LegacyFoodPropertiesBridge`.
 *
 * Standalone `new FoodProperties(6 args)` without paired facade accessors and standalone `FoodProperties.Builder#effect`
 * outside a paired builder facade remain unhandled and continue to refuse in `Neo2612ItemRecipeContracts.foods`.
 */
internal class Neo2612FoodFacade(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val helperPackage: String
) {
    private val bridgeFqn get() = "$helperPackage.LegacyFoodPropertiesBridge"
    private var used = false
    private val facadeClasses = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val builderFacadeClasses = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val handledCreations = Collections.newSetFromMap(IdentityHashMap<ObjectCreationExpr, Boolean>())
    private val handledBuilderCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    init {
        discoverFacades()
    }

    fun handles(creation: ObjectCreationExpr): Boolean = creation in handledCreations
    fun handles(call: MethodCallExpr): Boolean = call in handledBuilderCalls

    private fun discoverFacades() {
        for (unit in units) {
            for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val hasSixArgCtor = decl.findAll(ObjectCreationExpr::class.java).any { c ->
                    c.type.nameAsString == "FoodProperties" && c.arguments.size == 6 &&
                        runCatching { c.type.resolve().asReferenceType().qualifiedName }.getOrNull() == FOOD_PROPERTIES
                }
                val hasLegacyReaders = decl.findAll(MethodCallExpr::class.java).any { m ->
                    m.nameAsString in LEGACY_READERS && m.arguments.isEmpty() &&
                        runCatching { m.resolve().declaringType().qualifiedName }.getOrNull() == FOOD_PROPERTIES
                }
                if (hasSixArgCtor && hasLegacyReaders) {
                    facadeClasses += decl
                    used = true
                }
                val hasBuilderParam = decl.methods.any { m ->
                    m.parameters.any { p -> runCatching { p.type.resolve().describe() }.getOrNull() == "$FOOD_PROPERTIES.Builder" }
                }
                val hasBuilderCtor = decl.findAll(ObjectCreationExpr::class.java).any { c ->
                    c.type.nameAsString == "Builder" && c.arguments.isEmpty() &&
                        runCatching { c.type.resolve().asReferenceType().qualifiedName }.getOrNull() == "$FOOD_PROPERTIES.Builder"
                }
                val hasBuilderBuild = decl.findAll(MethodCallExpr::class.java).any { m ->
                    m.nameAsString == "build" && m.arguments.isEmpty() &&
                        runCatching { m.resolve().declaringType().qualifiedName }.getOrNull() == "$FOOD_PROPERTIES.Builder"
                }
                val hasLegacyBuilderSteps = decl.findAll(MethodCallExpr::class.java).any { m ->
                    m.nameAsString in setOf("fast", "effect", "usingConvertsTo") &&
                        runCatching { m.resolve().declaringType().qualifiedName }.getOrNull() == "$FOOD_PROPERTIES.Builder"
                }
                if (hasBuilderParam && hasBuilderCtor && hasBuilderBuild && hasLegacyBuilderSteps) {
                    builderFacadeClasses += decl
                    used = true
                }
            }
        }
    }

    fun plan(
        unit: CompilationUnit,
        actions: MutableList<() -> Unit>,
        claimedPossibleEffect: (ClassOrInterfaceType) -> Boolean = { false }
    ) {
        if (!used) return
        // Rewrite project-wide FoodProperties.PossibleEffect types (e.g. platform helpers & facade classes).
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "PossibleEffect" }) {
            if (claimedPossibleEffect(type)) continue
            if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != "$FOOD_PROPERTIES.PossibleEffect") continue
            actions += { check(type.replace(StaticJavaParser.parseClassOrInterfaceType("$bridgeFqn.PossibleEffect"))) }
        }
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl in facadeClasses) {
                // Rewrite nested legacy reader calls BEFORE replacing enclosing 6-arg constructor calls.
                for (call in decl.findAll(MethodCallExpr::class.java).filter { it.nameAsString in LEGACY_READERS && it.arguments.isEmpty() }) {
                    if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != FOOD_PROPERTIES) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val name = call.nameAsString
                    actions += {
                        check(call.replace(MethodCallExpr(StaticJavaParser.parseExpression(bridgeFqn), name, NodeList(scope.clone()))))
                    }
                }
                for (creation in decl.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "FoodProperties" && it.arguments.size == 6 }) {
                    if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != FOOD_PROPERTIES) continue
                    handledCreations += creation
                    actions += {
                        val args = NodeList(creation.arguments.map { it.clone() })
                        check(creation.replace(MethodCallExpr(StaticJavaParser.parseExpression(bridgeFqn), "create", args)))
                    }
                }
            }
            if (decl in builderFacadeClasses) {
                for (call in decl.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("fast", "effect", "usingConvertsTo") }) {
                    if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "$FOOD_PROPERTIES.Builder") {
                        handledBuilderCalls += call
                    }
                }
                for (type in decl.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "Builder" }) {
                    if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != "$FOOD_PROPERTIES.Builder") continue
                    actions += { check(type.replace(StaticJavaParser.parseClassOrInterfaceType("$bridgeFqn.Builder"))) }
                }
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFoodPropertiesBridge.java.template")
        ) { "Missing LegacyFoodPropertiesBridge template" }
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helperPackage)
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyFoodPropertiesBridge.java") to source)
    }

    private companion object {
        const val FOOD_PROPERTIES = "net.minecraft.world.food.FoodProperties"
        val LEGACY_READERS = setOf("eatSeconds", "usingConvertsTo", "effects")
    }
}
