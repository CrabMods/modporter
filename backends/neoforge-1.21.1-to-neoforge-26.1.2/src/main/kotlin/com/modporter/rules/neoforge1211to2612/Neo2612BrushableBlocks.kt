package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/** The two removed BrushableBlockEntity descriptors need the complete old algorithm, including its CHEST context. */
internal class Neo2612BrushableBlocks(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var calls = 0
    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Legacy brushing needs an owning support package" } }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.brush" }
    private val access get() = "$pkg.LegacyBrushableAccess"
    private val helper get() = "$pkg.LegacyBrushable"
    private val prefix by lazy { "modporter\$${owner.replace(Regex("[^A-Za-z0-9_]"), "_")}\$legacyBrush\$" }

    init {
        if (types.tryToSolveType(BRUSHABLE).isSolved) for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier !in METHODS) continue
                val resolution = runCatching { reference.resolve() }
                if (resolution.isFailure) {
                    val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                    require(scope?.isReferenceType != true || scope.asReferenceType().typeDeclaration.orElse(null)?.let(::brushOwner) != true) {
                        "Cannot bind possible legacy brush method reference: $reference"
                    }
                    continue
                }
                require(!legacy(resolution.getOrThrow())) { "Legacy brush method references need a creation-time capture transport: $reference" }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in METHODS || call.arguments.size != METHODS.getValue(call.nameAsString).size) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(BRUSHABLE), types)) continue
                val method = try { Neo2612Resolution.method(call, types) } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot bind possible legacy brushing call: $call", failure)
                }
                if (!legacy(method)) continue
                require(method.declaringType().qualifiedName == BRUSHABLE) { "Linked legacy brushing override needs virtual transport: $call" }
                val receiver = call.scope.orElse(null)
                require(receiver != null && receiver !is SuperExpr) { "Implicit or super brushing needs explicit dispatch transport: $call" }
                require(!com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                    "Legacy brush helper package is shadowed by a source value named com"
                }
                plans.getOrPut(unit) { mutableListOf() } += {
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(receiver)
                }
                calls++
            }
        }
        if (calls > 0) {
            validateProject()
            for (name in listOf(helper, access)) require(!Files.exists(project.resolve("src/main/java/${name.replace('.', '/')}.java"))) {
                "Legacy brush support collides with existing source $name"
            }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyBrushableMixin", source = render("LegacyBrushableMixin"), target = BRUSHABLE,
                targetSource = "net/minecraft/world/level/block/entity/BrushableBlockEntity.java",
                targetSourceSha256 = "d37024bfff474f53a67858b298a3fe70f2ce33847ecd08cff5ad719e0f65ed13",
                family = "legacy brushing and chest loot"
            ))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyBrushLevelRandomMixin", source = render("LegacyBrushLevelRandomMixin"), target = LEVEL,
                targetSource = "net/minecraft/world/level/Level.java",
                targetSourceSha256 = "24898ea2e42578785d981239525ac7bc0a6f765c075eae2a1350e32ae58b0cfe",
                family = "legacy brush direct random field"
            ))
        }
    }

    private fun validateProject() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                require(type.fullyQualifiedName.orElse("") !in setOf(BRUSHABLE, LEVEL)) { "A native brushing type is shadowed by project source" }
                val annotation = type.getAnnotationByName("Mixin").orElse(null)
                val target = annotation?.findAll(ClassExpr::class.java)
                    ?.any { runCatching { it.type.resolve().describe() == BRUSHABLE }.getOrDefault(false) } == true ||
                    annotation?.findAll(StringLiteralExpr::class.java)?.any { it.value.replace('/', '.') == BRUSHABLE } == true
                if (target) for (method in type.methods) {
                    val methodSelectors = method.annotations.filterIsInstance<NormalAnnotationExpr>()
                        .flatMap { it.pairs }.filter { it.nameAsString == "method" }
                    require(methodSelectors.all { pair -> pair.value is StringLiteralExpr ||
                        pair.value is ArrayInitializerExpr && pair.value.asArrayInitializerExpr().values.all { it is StringLiteralExpr } }) {
                        "Cannot classify a brushable mixin method selector: ${method.nameAsString}"
                    }
                    val selectors = method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.map { it.value }
                    require(method.nameAsString !in METHODS && selectors.none { selector -> METHODS.keys.any { selector == it || selector.startsWith("$it(") } }) {
                        "Source brush mixin hook needs its own old-body transport: ${method.nameAsString}"
                    }
                }
            }
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val oldInvocations = method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }
                    .any { literal -> METHODS.keys.any { literal.value.startsWith("L${BRUSHABLE.replace('.', '/')};$it(") } }
                require(!oldInvocations) { "A source mixin injection at an old brush invocation needs its own transport: ${method.nameAsString}" }
                if (method.nameAsString.startsWith(prefix)) throw IllegalArgumentException("Source method collides with legacy brushing bridge: ${method.nameAsString}")
                if (method.nameAsString !in METHODS || method.isStatic || method.isPrivate) continue
                require(!legacy(method.resolve())) { "Source brushing override needs virtual dispatch transport: ${method.declarationAsString}" }
            }
        }
    }

    private fun brushOwner(type: ResolvedReferenceTypeDeclaration): Boolean = type.qualifiedName == BRUSHABLE || type.allAncestors.any { it.qualifiedName == BRUSHABLE }
    private fun legacy(method: ResolvedMethodDeclaration): Boolean = !method.isStatic && method.name in METHODS &&
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() } == METHODS.getValue(method.name) &&
        method.returnType.describe() == (if (method.name == "brush") "boolean" else "void") &&
        brushOwner(method.declaringType())

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()
    fun generated(): Map<Path, String> = if (calls == 0) emptyMap() else listOf("LegacyBrushable", "LegacyBrushableAccess").associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to render(name).replace("@PACKAGE@", pkg)
    }
    fun notes(): List<ReportNote> = if (calls == 0) emptyList() else listOf(ReportNote(
        "1.21.1 brushable blocks",
        "Migrated $calls old brush/unpack call(s) with receiver and argument nodes evaluated once in source order. The emitted old-body bridge " +
            "keeps hit-direction/reset writes before the server guard, cooldown/progress, CHEST loot without TOOL, trigger/luck/seed/first-item " +
            "selection, changed notification, completion event, replacement and split/drop order. Its Level random accessor reads the same field " +
            "instead of introducing getRandom virtual dispatch. Old source SDK BrushableBlockEntity sha256 " +
            "7c76715da59d436a513faade2fee50199a4bc4e9938d3a902d349e4a5d9ace99. Source/linked overrides, legacy method references and brush mixin hooks " +
            "need explicit transports; unknown runtime tile subclasses fail closed. Native Mixin application remains a separate runtime gate."
    ))
    private fun render(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }.replace("@ACCESS@", access).replace("@PREFIX@", prefix)

    companion object {
        private const val BRUSHABLE = "net.minecraft.world.level.block.entity.BrushableBlockEntity"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private val METHODS = mapOf("brush" to listOf("long", PLAYER, "net.minecraft.core.Direction"), "unpackLootTable" to listOf(PLAYER))
        val names = listOf(BRUSHABLE, "brush", "unpackLootTable")
    }
}
