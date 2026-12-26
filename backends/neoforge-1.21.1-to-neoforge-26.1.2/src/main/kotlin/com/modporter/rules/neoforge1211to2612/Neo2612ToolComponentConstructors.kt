// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * Migrates NeoForge 1.21.1 `Tool` component constructor and `Tool.Rule` factory calls to 26.1.2:
 *
 * 1. `new Tool(rules, defaultMiningSpeed, damagePerBlock)` ->
 *    `new Tool(rules, defaultMiningSpeed, damagePerBlock, true)` (`canDestroyBlocksInCreative`
 *    defaults to `true`, matching 1.21.1 behavior).
 * 2. `Tool.Rule.{minesAndDrops,deniesDrops,overrideSpeed}(tagKey, ...)` where arg 0 resolves to
 *    `TagKey<Block>` -> wraps arg 0 with
 *    `BuiltInRegistries.acquireBootstrapRegistrationLookup(BuiltInRegistries.BLOCK).getOrThrow(tagKey)`.
 *
 * Verified against NeoForge 26.1.2 `net.minecraft.world.item.component.Tool` / `Tool.Rule`
 * descriptors and leaves already-migrated 4-arg calls, non-`Block` tags, and unrelated owners alone.
 */
internal class Neo2612ToolComponentConstructors(
    units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var ctorCount = 0
    private var ruleCount = 0

    init {
        if (types.tryToSolveType(TOOL).isSolved) {
            for (unit in units) {
                for (ctor in unit.findAll(ObjectCreationExpr::class.java)) {
                    if (ctor.arguments.size != 3 || ctor.anonymousClassBody.isPresent) continue
                    val resolvedCtor = runCatching { Neo2612Resolution.constructor(ctor, types) }.getOrNull()
                    val isTool = if (resolvedCtor != null) {
                        resolvedCtor.declaringType().qualifiedName == TOOL && resolvedCtor.numberOfParams == 3
                    } else {
                        // Tool is a final record with one 3-arg ctor in 1.21.1 and one 4-arg ctor in 26.1.2;
                        // poly-expression arguments like List.of() can defeat constructor overload resolution.
                        val typeName = runCatching { ctor.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        typeName == TOOL
                    }
                    if (!isTool) continue
                    plans.getOrPut(unit) { mutableListOf() } += {
                        ctor.addArgument(BooleanLiteralExpr(true))
                    }
                    ctorCount++
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    val name = call.nameAsString
                    if (name !in RULE_FACTORIES) continue
                    val expectedArgs = if (name == "deniesDrops") 1 else 2
                    if (call.arguments.size != expectedArgs) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                    val isToolRule = if (resolved != null) {
                        resolved.declaringType().qualifiedName == TOOL_RULE && resolved.isStatic
                    } else {
                        val scopeType = call.scope.orElse(null)?.let { s ->
                            runCatching { s.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                                ?: runCatching {
                                    if (s.toString() == TOOL_RULE) TOOL_RULE
                                    else if (s.toString() == "Tool.Rule" && unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOL }) TOOL_RULE
                                    else null
                                }.getOrNull()
                        }
                        scopeType == TOOL_RULE
                    }
                    if (!isToolRule) continue
                    val arg0 = call.getArgument(0)
                    val arg0Type = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                        ?: continue
                    if (arg0Type != BLOCK_TAG) continue
                    plans.getOrPut(unit) { mutableListOf() } += {
                        val original = call.getArgument(0)
                        val wrapped = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                            "net.minecraft.core.registries.BuiltInRegistries.acquireBootstrapRegistrationLookup(" +
                                "net.minecraft.core.registries.BuiltInRegistries.BLOCK).getOrThrow($original)"
                        )
                        call.setArgument(0, wrapped)
                    }
                    ruleCount++
                }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    fun notes(): List<ReportNote> = if (ctorCount == 0 && ruleCount == 0) emptyList() else listOf(
        ReportNote(
            "Tool component constructors",
            "Migrated $ctorCount 3-arg Tool constructor call(s) to 4-arg with canDestroyBlocksInCreative=true " +
                "and $ruleCount Tool.Rule TagKey<Block> factory call(s) to bootstrap HolderSet lookups."
        )
    )

    companion object {
        private const val TOOL = "net.minecraft.world.item.component.Tool"
        private const val TOOL_RULE = "net.minecraft.world.item.component.Tool.Rule"
        private const val BLOCK_TAG = "net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>"
        private val RULE_FACTORIES = setOf("minesAndDrops", "deniesDrops", "overrideSpeed")
        val names = listOf(TOOL, "Tool", "Tool.Rule", "minesAndDrops", "deniesDrops", "overrideSpeed")
    }
}
