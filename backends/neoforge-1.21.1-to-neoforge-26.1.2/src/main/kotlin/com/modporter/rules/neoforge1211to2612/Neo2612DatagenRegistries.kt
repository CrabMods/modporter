// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.*

/**
 * Compose source-proven registry families once, before the original data providers capture their shared lookup.
 * No DataProvider is added: native RegistryPatchGenerator supplies genuine holders while source providers retain
 * their names, ordering and resource ownership. RegistryPatchGenerator.java (26.1.2.126):
 * 00249fcec8455ff24a4972336a32b3ec08667590b28b32acdc19f4406806a050.
 */
internal class Neo2612DatagenRegistries(private val project: Path, units: List<CompilationUnit>) {
    private val hasDatagen = hasDatagenEntryPoint(units)
    private val staticRegistries = Neo2612StaticDatapackRegistriesDatagen(project, units)
    private val bootstraps = if (!hasDatagen) emptyList() else (listOfNotNull(
        Neo2612JukeboxDatagen(project, units).bootstrap(),
        Neo2612TrimPatternDatagen(project, units).bootstrap()
    ) + staticRegistries.bootstraps()).sortedBy { it.registry }
    private val module = GradleModLayout.modModule(project)
    private val pkg by lazy {
        val id = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Datagen registry lookup needs one literal project mod id"
        }
        "com.modporter.generated.$id.v2612.datagen"
    }
    private val helper by lazy { "$pkg.LegacyDatagenRegistries" }
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    init {
        require(bootstraps.map { it.registry }.distinct().size == bootstraps.size &&
            bootstraps.map { it.method }.distinct().size == bootstraps.size) {
            "Datagen registry bootstrap families overlap"
        }
        require(bootstraps.all { it.registry.matches(Regex("[A-Z][A-Z0-9_]*")) &&
            it.method.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*")) && it.source.isNotBlank() }) {
            "Datagen registry bootstrap family has no valid native registry or method"
        }
        if (bootstraps.isNotEmpty()) wire(units)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    fun generated(): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        staticRegistries.preservedResources().forEach { (preservedPath, content) ->
            if (preservedPath.exists()) require(preservedPath.readText() == content) {
                "Preserved datapack resource collides with different content: $preservedPath"
            } else {
                result[preservedPath] = content
            }
        }
        if (bootstraps.isEmpty()) return result
        val path = module.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDatagenRegistries.java")
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyDatagenRegistries.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("@REGISTRATIONS@", bootstraps.joinToString("\n") {
                "        builder.add(net.minecraft.core.registries.Registries.${it.registry}, LegacyDatagenRegistries::${it.method});"
            })
            .replace("@BOOTSTRAPS@", bootstraps.joinToString("\n") { it.source })
        if (path.exists()) require(path.readText() == source) {
            "Generated datagen registry support collides with different source: $path"
        }
        result[path] = source
        return result
    }

    fun retiredFiles(): Map<Path, String> = staticRegistries.retiredFiles()

    fun notes(): List<ReportNote> = if (bootstraps.isEmpty()) emptyList() else
        bootstraps.flatMap { it.notes } + ReportNote("Shared datagen registry lookup",
            "Source-proven ${bootstraps.joinToString { it.registry }} entries enrich one native registry lookup future. " +
                "All bound direct handler consumers share that future; original data providers retain their identities and outputs.")

    private fun wire(units: List<CompilationUnit>) {
        var handlers = 0
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            val event = method.parameters.filter(::gatherDataParameter).singleOrNull() ?: continue
            val body = method.body.orElse(null) ?: continue
            val getterCalls = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "getLookupProvider" && call.arguments.isEmpty() && eventReceiver(call, event)
            }
            if (getterCalls.isEmpty()) continue
            require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == "com" } &&
                unit.findAll(Parameter::class.java).none { it.nameAsString == "com" }) {
                "Registry datagen helper package is shadowed by a source value named com"
            }
            handlers++
            val existingComposition = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "createDatapackRegistryObjects" && eventReceiver(call, event)
            }
            require(existingComposition.isEmpty()) {
                "GatherData handler already composes datapack registry objects; safe registry bootstrap composition is unproven: ${existingComposition.joinToString()}"
            }
            val enrichmentCalls = method.findAll(MethodCallExpr::class.java).filter(::helperCall)
            val wrapped = getterCalls.filter { getter ->
                val parent = getter.parentNode.orElse(null) as? MethodCallExpr
                parent != null && helperCall(parent) && parent.arguments.singleOrNull() === getter
            }
            if (wrapped.isNotEmpty()) {
                require(wrapped.size == 1 && getterCalls.size == 1 && enrichmentCalls.size == 1) {
                    "GatherData handler has partially or repeatedly enriched registry lookups instead of one shared future: $method"
                }
                val enrichment = wrapped.single().parentNode.orElseThrow() as MethodCallExpr
                val binding = enrichment.parentNode.orElse(null) as? VariableDeclarator
                val declaration = binding?.parentNode?.orElse(null) as? VariableDeclarationExpr
                require(binding != null && binding.initializer.orElse(null) === enrichment &&
                    binding.type.toString() == LOOKUP_FUTURE && declaration?.variables?.singleOrNull() === binding &&
                    directStatement(enrichment, body) is ExpressionStmt) {
                    "Existing registry enrichment is not a direct shared lookup future declaration: $enrichment"
                }
                continue
            }
            require(enrichmentCalls.isEmpty()) {
                "Datagen registry enrichment has an unreviewed binding or is after getLookupProvider in $method"
            }
            getterCalls.forEach { getter ->
                val statement = directStatement(getter, body)
                require(statement is ExpressionStmt) {
                    "GatherDataEvent#getLookupProvider is not in a direct expression/variable statement: $statement"
                }
            }
            val first = getterCalls.minWithOrNull(compareBy({ line(it) }, { column(it) }))!!
            val firstStatement = directStatement(first, body)
            require(body.statements.indexOf(firstStatement) >= 0) { "Cannot locate first GatherDataEvent#getLookupProvider statement: $first" }
            val names = unit.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            val lookupName = generateSequence(0) { it + 1 }.map { suffix ->
                "modporterDatagenLookup" + if (suffix == 0) "" else suffix.toString()
            }.first { it !in names }
            plans.getOrPut(unit) { mutableListOf() } += {
                val index = body.statements.indexOf(firstStatement)
                require(index >= 0) { "GatherData lookup statement moved before registry enrichment could be inserted: $firstStatement" }
                val initializer = StaticJavaParser.parseStatement("$LOOKUP_FUTURE $lookupName = $helper.enrich(${first.clone()});")
                getterCalls.forEach { getter ->
                    require(getter.replace(NameExpr(lookupName))) { "GatherData lookup moved before its shared future could be wired: $getter" }
                }
                body.addStatement(index, initializer)
            }
        }
        require(handlers > 0) { "Canonical source registry entries have no GatherData handler with a bound getLookupProvider call" }
    }

    private fun hasDatagenEntryPoint(units: List<CompilationUnit>): Boolean = units.any { unit ->
        unit.findAll(MethodDeclaration::class.java).any { method ->
            method.parameters.any(::gatherDataParameter)
        } || unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { type ->
            runCatching {
                val resolved = type.resolve()
                resolved.qualifiedName == DATA_PROVIDER || resolved.allAncestors.any { it.qualifiedName == DATA_PROVIDER }
            }.getOrDefault(false)
        } || unit.findAll(MethodCallExpr::class.java).any { call ->
            (call.nameAsString == "smithingTrim" && call.arguments.size == 4 &&
                methodOwner(call) == SMITHING_TRIM_BUILDER) ||
                (call.nameAsString == "add" && call.arguments.size == 2 &&
                    methodOwner(call) == REGISTRY_SET_BUILDER)
        }
    }

    private fun gatherDataParameter(parameter: Parameter): Boolean =
        runCatching { parameter.type.resolve().describe() }.getOrNull() in GATHER_EVENTS

    private fun eventReceiver(call: MethodCallExpr, parameter: Parameter): Boolean {
        val scope = call.scope.orElse(null) as? NameExpr ?: return false
        if (scope.nameAsString != parameter.nameAsString) return false
        val receiver = runCatching { scope.resolve().toAst().orElse(null) }.getOrElse {
            throw IllegalArgumentException("Cannot bind GatherDataEvent receiver $scope", it)
        }
        require(receiver === parameter) { "GatherDataEvent receiver is not the handler parameter: $call" }
        val owner = methodOwner(call)
            ?: throw IllegalArgumentException("Cannot bind GatherDataEvent#${call.nameAsString}: $call")
        return owner == GATHER_DATA
    }

    private fun helperCall(call: MethodCallExpr): Boolean =
        call.nameAsString == "enrich" && call.scope.map { it.toString() == helper }.orElse(false) && call.arguments.size == 1

    private fun directStatement(node: Node, body: com.github.javaparser.ast.stmt.BlockStmt): Statement {
        var current = node
        while (current.parentNode.orElse(null) !== body) {
            current = current.parentNode.orElseThrow { IllegalArgumentException("Lookup is detached from GatherData handler body: $node") }
            require(current !is LambdaExpr && current !is MethodDeclaration) {
                "GatherDataEvent#getLookupProvider is deferred or outside the direct handler body: $node"
            }
        }
        return current as? Statement
            ?: throw IllegalArgumentException("GatherDataEvent#getLookupProvider has no direct handler statement: $node")
    }

    private fun methodOwner(call: MethodCallExpr): String? =
        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    private fun line(node: Node): Int = node.range.map { it.begin.line }.orElse(Int.MAX_VALUE)
    private fun column(node: Node): Int = node.range.map { it.begin.column }.orElse(Int.MAX_VALUE)

    private companion object {
        const val GATHER_DATA = "net.neoforged.neoforge.data.event.GatherDataEvent"
        const val DATA_PROVIDER = "net.minecraft.data.DataProvider"
        const val SMITHING_TRIM_BUILDER = "net.minecraft.data.recipes.SmithingTrimRecipeBuilder"
        const val REGISTRY_SET_BUILDER = "net.minecraft.core.RegistrySetBuilder"
        const val LOOKUP_FUTURE = "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>"
        val GATHER_EVENTS = setOf(GATHER_DATA, "$GATHER_DATA.Client", "$GATHER_DATA.Server")
    }
}
