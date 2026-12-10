// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Closes the removed 1.21.1 `Tier#createToolProperties(tag).isCorrectForDrops(state)` query over native, loaded tags.
 *
 * The target ToolMaterial bootstrap helper cannot run during gameplay. This rule therefore accepts only the immediate
 * boolean consumer and emits a two-stage helper call. The first stage retains receiver/tag evaluation, the null check,
 * both native tag lookups and the speed read before the outer state expression is evaluated. Missing, pre-bind or
 * reload-omitted tags fail explicitly; the rule never manufactures a target `HolderSet.Named` or mutates registry data.
 */
internal class Neo2612ToolDropQueries(
    private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver
) {
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.tooldrops" }
    private val helper get() = "$pkg.LegacyToolDropQueries"
    private var count = 0

    init {
        if (types.tryToSolveType(TIER).isSolved) {
            validateOverridesAndReferences()
            for (unit in units) {
                for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == CREATE }) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(TIER), types)) continue
                    val method = Neo2612Resolution.method(call, types)
                    if (!tierOwner(method)) continue
                    require(legacySignature(method)) {
                        "Tier#createToolProperties has an unsupported descriptor or generic block tag: $call"
                    }
                    require(method.declaringType().qualifiedName == TIER) {
                        "Linked Tier#createToolProperties override needs a separate virtual transport: $call"
                    }
                    val receiver = call.scope.orElse(null)
                    require(receiver != null && receiver !is SuperExpr) {
                        "Tier#createToolProperties needs an ordinary receiver: $call"
                    }
                    val consumer = call.parentNode.orElse(null) as? MethodCallExpr
                    require(consumer != null && consumer.scope.orElse(null) === call && correctForDrops(Neo2612Resolution.method(consumer, types))) {
                        "Tier#createToolProperties must be consumed immediately by Tool#isCorrectForDrops(BlockState): $call"
                    }
                    require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                        "Tool-drop support package is shadowed by a value named com"
                    }
                    plans.getOrPut(unit) { mutableListOf() } += {
                        val currentReceiver = call.scope.orElseThrow()
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.setName("create")
                        call.arguments.addFirst(currentReceiver)
                    }
                    count++
                }
            }
        }
        if (count > 0) {
            val output = project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyToolDropQueries.java")
            require(!Files.exists(output)) { "Tool-drop support collides with source: $output" }
        }
    }

    private fun validateOverridesAndReferences() {
        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == CREATE }) {
                val resolution = runCatching { reference.resolve() }
                if (resolution.isFailure) {
                    val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                    val tier = scope?.isReferenceType == true && scope.asReferenceType().let {
                        it.qualifiedName == TIER || it.allAncestors.any { ancestor -> ancestor.qualifiedName == TIER }
                    }
                    require(!tier) { "Cannot bind possible Tier#createToolProperties method reference: $reference" }
                } else require(!tierOwner(resolution.getOrThrow())) {
                    "Tier#createToolProperties method references need a separate value transport: $reference"
                }
            }
            for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == CREATE }) {
                val resolution = runCatching { method.resolve() }
                if (resolution.isFailure) {
                    val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val owner = runCatching { declaration?.resolve() }.getOrNull()
                    val tier = owner != null && (owner.qualifiedName == TIER || owner.allAncestors.any { it.qualifiedName == TIER })
                    require(!tier) { "Cannot bind possible source Tier#createToolProperties override: ${method.declarationAsString}" }
                } else {
                    val resolved = resolution.getOrThrow()
                    require(!tierOwner(resolved) || resolved.declaringType().qualifiedName == TIER) {
                        "Source Tier#createToolProperties override needs a separate virtual transport: ${method.declarationAsString}"
                    }
                }
            }
        }
    }

    private fun tierOwner(method: ResolvedMethodDeclaration): Boolean {
        val owner = method.declaringType()
        return owner.qualifiedName == TIER || owner.allAncestors.any { it.qualifiedName == TIER }
    }

    private fun legacySignature(method: ResolvedMethodDeclaration) = !method.isStatic && method.name == CREATE &&
        method.numberOfParams == 1 && method.returnType.describe() == TOOL &&
        method.getParam(0).type.describe() == "$TAG<$BLOCK>"

    private fun correctForDrops(method: ResolvedMethodDeclaration) = !method.isStatic && method.name == CORRECT &&
        method.numberOfParams == 1 && method.returnType.describe() == "boolean" &&
        method.getParam(0).type.describe() == BLOCK_STATE && method.declaringType().qualifiedName == TOOL

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    fun generated(): Map<Path, String> = if (count == 0) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyToolDropQueries.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyToolDropQueries.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    fun notes(): List<ReportNote> = if (count == 0) emptyList() else listOf(ReportNote(
        "Closed tool drop queries",
        "Migrated $count immediate Tier#createToolProperties(tag).isCorrectForDrops(state) query(s). Receiver, mining-tag, " +
            "incorrect-tag lookup, speed read, mining-tag lookup and outer state evaluation retain their 1.21.1 order. " +
            "The compatibility boundary requires both block tags to be present and bound in the native registry; pre-bind, " +
            "missing, runtime-created or reload-omitted tags fail explicitly instead of silently mutating target registry state. " +
            "Escaping Tool values, method references and Tier overrides require separate transports. Native loaded-tag and reload " +
            "behavior remains a runtime gate."
    ))

    companion object {
        private const val TIER = "net.minecraft.world.item.Tier"
        private const val TOOL = "net.minecraft.world.item.component.Tool"
        private const val TAG = "net.minecraft.tags.TagKey"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val CREATE = "createToolProperties"
        private const val CORRECT = "isCorrectForDrops"
        val names = listOf(TIER, TOOL, CREATE, CORRECT)
    }
}
