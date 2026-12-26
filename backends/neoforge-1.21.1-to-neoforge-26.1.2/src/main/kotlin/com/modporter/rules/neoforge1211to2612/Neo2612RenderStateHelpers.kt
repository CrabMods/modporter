package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.ReportNote
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.util.zip.ZipFile

/** A public library member a port withheld because 26.1.2 has no counterpart for what it did; see [Neo2612RenderStateHelpers]. */
@Serializable data class WithheldMember(val owner: String, val method: String, val parameters: List<String>, val reason: String)

/** `META-INF/modporter/withheld-members.json` of a ported library or mod. */
@Serializable data class WithheldMemberManifest(val schemaVersion: Int, val from: String, val to: String, val library: String,
    val members: List<WithheldMember> = emptyList())

internal object WithheldMembers {
    const val MANIFEST = "META-INF/modporter/withheld-members.json"
    val json = Json { prettyPrint = true; encodeDefaults = true }
}

/**
 * Global GUI render state helpers. 1.21.1 `RenderSystem.setShader`, `setShaderTexture` and `setShaderColor` (1.21.1
 * `com/mojang/blaze3d/systems/RenderSystem.java`) set process-wide state that later immediate draws read; 26.1.2 removed
 * all three (its GUI draws carry their own pipeline, texture and colour). A static project method whose body only sets
 * that state (directly, through other such helpers, or with locals computed by side-effect-free arithmetic and pure
 * project functions) draws nothing itself: its effect lives entirely in the draws its callers make afterwards, so it has
 * no 26.1.2 body. Such a helper with a call site or method reference in the project fails closed at that site (the draw
 * that follows needs its own transport). A helper nothing in the project calls is withheld from the port: it is removed
 * with a report note, and when it is public API it is listed in [WithheldMembers.MANIFEST] so that a dependent's port
 * fails closed on any use of it ([Neo2612WithheldMembers]) instead of linking a member that no longer exists.
 */
class Neo2612RenderStateHelpers {
    companion object {
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private val REMOVED = setOf("setShader", "setShaderTexture", "setShaderColor")
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(RENDER_SYSTEM)
        private const val REASON = "sets only 1.21.1 global render state (RenderSystem.setShader/setShaderTexture/setShaderColor), which 26.1.2 removed; " +
            "its effect belongs to the caller's following draws, which need their own transport"
    }

    private var analyzed: Path? = null
    private var analyzedUnits: List<CompilationUnit>? = null
    private val helpers = linkedMapOf<String, MethodDeclaration>()
    private val withheld = mutableListOf<WithheldMember>()
    private val notes = mutableListOf<ReportNote>()

    private fun signature(method: MethodDeclaration): String? = runCatching { method.resolve().qualifiedSignature }.getOrNull()

    private fun calledSignature(call: MethodCallExpr): String? = runCatching { call.resolve().qualifiedSignature }.getOrNull()

    /** A pure project function: static, a single `return` of a pure expression. */
    private fun pureFunction(call: MethodCallExpr, depth: Int): Boolean {
        if (depth > 6) return false
        val declaration = runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return false
        if (!declaration.isStatic) return false
        val statement = declaration.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        return statement.expression.map { pure(it, depth + 1) }.orElse(false) && call.arguments.all { pure(it, depth + 1) }
    }

    private fun pure(expression: Expression, depth: Int = 0): Boolean = when (expression) {
        is LiteralExpr, is NameExpr -> true
        is EnclosedExpr -> pure(expression.inner, depth)
        is CastExpr -> pure(expression.expression, depth)
        is BinaryExpr -> pure(expression.left, depth) && pure(expression.right, depth)
        is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS, UnaryExpr.Operator.BITWISE_COMPLEMENT,
            UnaryExpr.Operator.LOGICAL_COMPLEMENT) && pure(expression.expression, depth)
        is ConditionalExpr -> pure(expression.condition, depth) && pure(expression.thenExpr, depth) && pure(expression.elseExpr, depth)
        // A static method reference evaluates no receiver when created.
        is MethodReferenceExpr -> expression.scope is TypeExpr
        is MethodCallExpr -> pureFunction(expression, depth)
        else -> false
    }

    private fun stateCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString !in REMOVED) return false
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        return resolved.isStatic && resolved.declaringType().qualifiedName == RENDER_SYSTEM && call.arguments.all { pure(it) }
    }

    /** Every statement sets render state, calls a [candidates] helper, or declares pure locals; at least one is a state call. */
    private fun onlyState(method: MethodDeclaration, candidates: Set<String>): Boolean {
        val statements = method.body.orElse(null)?.statements ?: return false
        if (statements.isEmpty()) return false
        return statements.all { statement ->
            val expression = (statement as? ExpressionStmt)?.expression ?: return@all false
            when (expression) {
                is MethodCallExpr -> stateCall(expression) || calledSignature(expression) in candidates && expression.arguments.all { pure(it) }
                is VariableDeclarationExpr -> expression.variables.all { variable -> variable.initializer.map { pure(it) }.orElse(false) }
                else -> false
            }
        }
    }

    private fun analyze(project: Path, units: List<CompilationUnit>) {
        // Each pass run parses the project afresh: the helpers are bound to these units' nodes.
        if (analyzed == project && analyzedUnits === units) return
        analyzed = project
        analyzedUnits = units
        helpers.clear(); withheld.clear(); notes.clear()
        // Only units that name RenderSystem can hold a state call; helpers of helpers live in the same set.
        val methods = units.filter { unit -> unit.toString().contains("RenderSystem") }
            .flatMap { it.findAll(MethodDeclaration::class.java) }.filter { it.isStatic && it.body.isPresent }
        var candidates = methods.mapNotNull { method -> signature(method)?.let { it to method } }.toMap()
        while (true) {
            val kept = candidates.filterValues { onlyState(it, candidates.keys) }
            if (kept.size == candidates.size) break
            candidates = kept
        }
        if (candidates.isEmpty()) return
        helpers.putAll(candidates)
        val inside = helpers.values.toList()
        val simple = inside.map { it.nameAsString }.toSet()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in simple) continue
                if (inside.any { helper -> call.findAncestor(MethodDeclaration::class.java).orElse(null) === helper }) continue
                val called = calledSignature(call) ?: continue
                require(called !in helpers) { "Call to global render state helper $called needs a transport of the draws that follow it: $call" }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier !in simple) continue
                val called = runCatching { reference.resolve().qualifiedSignature }.getOrNull() ?: continue
                require(called !in helpers) { "Reference to global render state helper $called needs a transport of the draws that follow it: $reference" }
            }
        }
        for ((qualified, method) in helpers) {
            val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            val exported = type != null && type.isPublic && (method.isPublic || method.isProtected)
            val resolved = method.resolve()
            if (exported) withheld += WithheldMember(resolved.declaringType().qualifiedName, method.nameAsString,
                (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }, REASON)
            notes += ReportNote("Withheld global render state helper",
                "$qualified ${if (exported) "(public API, listed in ${WithheldMembers.MANIFEST})" else ""}: nothing in the project calls it, and it $REASON")
        }
    }

    fun plan(project: Path, unit: CompilationUnit, units: List<CompilationUnit>): List<() -> Unit> {
        analyze(project, units)
        val removed = unit.findAll(MethodDeclaration::class.java).filter { method -> helpers.values.any { it === method } }
        if (removed.isEmpty()) return emptyList()
        return listOf({
            // The lexical printer keeps a removed member's own comment unless it leaves first.
            removed.forEach { method -> method.comment.ifPresent { it.remove() }; method.remove() }
            ClientContracts.dropUnused(unit, setOf("RenderSystem", "GameRenderer"))
        })
    }

    fun notes(): List<ReportNote> = notes.toList()

    /** Public members other rules withheld from [project] (Neo2612LibraryDatagen); listed in the same manifest. */
    private val external = linkedMapOf<Path, MutableList<WithheldMember>>()

    fun withhold(project: Path, member: WithheldMember) {
        val members = external.getOrPut(project) { mutableListOf() }
        if (member !in members) members += member
    }

    fun generated(project: Path): Map<Path, String> {
        val members = (if (analyzed == project) withheld.toList() else emptyList()) + external[project].orEmpty()
        if (members.isEmpty()) return emptyMap()
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Withheld member manifest needs a literal owning mod_id or rootProject.name" }
        val manifest = WithheldMemberManifest(1, "neoforge@1.21.1", "neoforge@26.1.2", owner, members)
        return mapOf(project.resolve("src/main/resources/${WithheldMembers.MANIFEST}") to
            WithheldMembers.json.encodeToString(WithheldMemberManifest.serializer(), manifest) + "\n")
    }
}

/**
 * The consumer side of [Neo2612RenderStateHelpers]: a call to, or a reference of, a member that a pinned port candidate
 * on the source classpath withheld fails closed with the library's stated reason.
 */
class Neo2612WithheldMembers(private val candidates: PortCandidateCatalog, private val target: PlatformCoordinate,
                             private val modules: () -> List<ResolvedSourceModule>) {
    private val members by lazy {
        val keys = modules().map { it.key }.toSet()
        candidates.verifyFor(target).filter { it.entry.sourceModules().any(keys::contains) }.flatMap { pin ->
            ZipFile(pin.artifact.toFile()).use { jar ->
                val entry = jar.getEntry(WithheldMembers.MANIFEST) ?: return@use emptyList()
                val manifest = jar.getInputStream(entry).use { Json.decodeFromString(WithheldMemberManifest.serializer(), it.readBytes().decodeToString()) }
                require(manifest.schemaVersion == 1 && manifest.from == "neoforge@1.21.1" && manifest.to == target.toString()) {
                    "Withheld member manifest of ${pin.entry.sourceModule} is for another route: ${manifest.from} -> ${manifest.to}"
                }
                manifest.members
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (members.isEmpty()) return emptyList()
        val names = members.map { it.method }.toSet()
        val uses = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names }.map { it to runCatching { it.resolve() }.getOrNull() } +
            unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }.map { it to runCatching { it.resolve() }.getOrNull() }
        for ((use, resolved) in uses) {
            if (resolved == null) continue
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            val member = members.firstOrNull { it.owner == resolved.declaringType().qualifiedName && it.method == resolved.name && it.parameters == parameters } ?: continue
            throw IllegalArgumentException("${member.owner}#${member.method}(${member.parameters.joinToString()}) was withheld by its 26.1.2 port: it ${member.reason}: $use")
        }
        return emptyList()
    }
}
