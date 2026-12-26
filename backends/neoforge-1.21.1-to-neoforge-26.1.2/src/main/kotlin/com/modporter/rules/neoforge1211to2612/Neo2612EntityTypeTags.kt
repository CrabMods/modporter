package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 21.1.230 EntityType.java (c1a6d97f610fe2cbef77ec17b3cf20cb90e3f5a86569de27a6d9306c16f1c08f)
 * reads its private holder for both is(TagKey) and is(HolderSet). The target removed both methods but retains
 * that field. A pinned accessor preserves the field read rather than introducing the virtual public getter.
 */
internal class Neo2612EntityTypeTags(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var count = 0
    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "EntityType tag queries need an owning support package" } }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.entitytypes" }
    private val helper get() = "$pkg.LegacyEntityTypeTags"
    private val access get() = "$pkg.LegacyEntityTypeTagAccess"
    private val hook by lazy { "modporter\$${owner.replace(Regex("[^A-Za-z0-9_]"), "_")}\$entityTypeTagHolder" }

    init {
        // Small standalone source fixtures and unrelated modules may have no EntityType SDK at all.
        for (unit in if (types.tryToSolveType(ENTITY_TYPE).isSolved) units else emptyList()) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != "is") continue
                val scopeInfo = runCatching { Neo2612Resolution.referenceScopeClassification(reference.scope, types) }.getOrNull()
                val scopeDecl = scopeInfo?.type?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                val resolution = runCatching { reference.resolve() }
                if (resolution.isFailure) {
                    if (reference.scope is SuperExpr && scopeDecl != null && entityOwner(scopeDecl)) {
                        throw IllegalArgumentException("Super EntityType tag method reference needs an explicit transport: $reference")
                    }
                    if (scopeInfo != null && scopeDecl?.qualifiedName == ENTITY_TYPE) {
                        val declaredIs = scopeDecl.declaredMethods.filter { it.name == "is" }
                        if (declaredIs.isNotEmpty() && declaredIs.all(::legacy)) {
                            rewriteMethodReference(unit, reference, scopeInfo.isTypeReference)
                            continue
                        }
                    }
                    if (scopeDecl != null && entityOwner(scopeDecl))
                        throw IllegalArgumentException("Cannot bind EntityType tag method reference: $reference", resolution.exceptionOrNull())
                    continue
                }
                val resolved = resolution.getOrThrow()
                if (!legacy(resolved)) continue
                require(resolved.declaringType().qualifiedName == ENTITY_TYPE) {
                    "Linked EntityType is override needs an explicit virtual transport: $reference"
                }
                require(reference.scope !is SuperExpr) { "Super EntityType tag method reference needs an explicit transport: $reference" }
                val isTypeReference = scopeInfo?.isTypeReference
                    ?: throw IllegalArgumentException("Cannot classify EntityType tag method reference scope: $reference")
                rewriteMethodReference(unit, reference, isTypeReference)
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "is" || call.arguments.size != 1) continue
                if (!possibleArgument(call.getArgument(0))) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(ENTITY_TYPE), types)) continue
                val method = try { Neo2612Resolution.method(call, types) } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot bind possible EntityType tag query: $call", failure)
                }
                if (!legacy(method)) continue
                require(method.declaringType().qualifiedName == ENTITY_TYPE) {
                    "Linked EntityType is override needs an explicit virtual transport: $call"
                }
                val receiver = call.scope.orElse(null)
                require(receiver != null && receiver !is SuperExpr) { "Implicit or super EntityType tag dispatch needs an explicit transport: $call" }
                count++
                actions.getOrPut(unit) { mutableListOf() } += {
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(receiver)
                }
            }
        }
        if (count > 0) {
            require(units.none { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { it.fullyQualifiedName.orElse("") == ENTITY_TYPE } }) {
                "A source shadow of native EntityType cannot use its pinned holder accessor"
            }
            for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
                if (method.nameAsString == "is" && method.parameters.size == 1 && !method.isStatic && !method.isPrivate)
                    require(!legacy(method.resolve())) { "Source EntityType is override needs an explicit virtual transport: ${method.declarationAsString}" }
            }
            for (unit in actions.keys) require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "EntityType tag helper package is shadowed by a source value named com"
            }
            for (name in listOf(helper, access)) require(!Files.exists(project.resolve("src/main/java/${name.replace('.', '/')}.java"))) {
                "EntityType tag support collides with existing source $name"
            }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityTypeTagAccessor",
                source = resource("LegacyEntityTypeTagAccessor.java.template").replace("@ACCESS@", access).replace("@HOOK@", hook),
                target = ENTITY_TYPE,
                targetSource = "net/minecraft/world/entity/EntityType.java",
                targetSourceSha256 = "c7c91de97d8f40e5a1056facebf3a1c26ec2d2d5f48163a26664775f9c974e56",
                family = "legacy EntityType tag membership"
            ))
        }
    }

    private fun rewriteMethodReference(unit: CompilationUnit, reference: MethodReferenceExpr, isTypeReference: Boolean) {
        count++
        val scope = reference.scope
        if (isTypeReference) {
            actions.getOrPut(unit) { mutableListOf() } += {
                reference.setScope(com.github.javaparser.ast.expr.TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper)))
            }
        } else {
            actions.getOrPut(unit) { mutableListOf() } += {
                val receiver: Expression = if (scope is com.github.javaparser.ast.expr.TypeExpr) {
                    StaticJavaParser.parseExpression(scope.type.asString())
                } else {
                    scope
                }
                val bound = MethodCallExpr(StaticJavaParser.parseExpression(helper), "bound").addArgument(receiver)
                reference.setScope(bound)
            }
        }
    }

    private fun entityOwner(type: ResolvedReferenceTypeDeclaration): Boolean =
        type.qualifiedName == ENTITY_TYPE || type.allAncestors.any { it.qualifiedName == ENTITY_TYPE }

    /** The two native signatures cannot accept Item/Block values or tags/sets of those domains, even if a lambda
     * receiver is not inferable by the legacy solver. Unknown types retain the normal fail-closed owner proof. */
    private fun possibleArgument(expression: Expression): Boolean = runCatching {
        var argument = expression
        while (argument.isEnclosedExpr) argument = argument.asEnclosedExpr().inner
        if (argument.isLambdaExpr || argument.isMethodReferenceExpr || argument.isNullLiteralExpr) return@runCatching true
        val type = Neo2612Resolution.type(argument, types)
        if (type.isTypeVariable || type.isWildcard) return@runCatching true
        if (!type.isReferenceType) return@runCatching false
        val reference = type.asReferenceType()
        (listOf(reference) + reference.allAncestors).filter { it.qualifiedName in QUERY_TYPES }.any { candidate ->
            val element = candidate.typeParametersValues().singleOrNull()
            element == null || !element.isReferenceType || element.asReferenceType().qualifiedName == ENTITY_TYPE
        }
    }.getOrDefault(true)

    private fun legacy(method: ResolvedMethodDeclaration): Boolean = !method.isStatic && method.name == "is" &&
        method.numberOfParams == 1 && method.returnType.describe() == "boolean" &&
        method.getParam(0).type.erasure().describe() in setOf("net.minecraft.tags.TagKey", "net.minecraft.core.HolderSet") &&
        entityOwner(method.declaringType())

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = if (count == 0) emptyMap() else listOf("LegacyEntityTypeTags", "LegacyEntityTypeTagAccess").associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to
            resource("$name.java.template").replace("@PACKAGE@", pkg).replace("@HOOK@", hook)
    }

    fun notes(): List<ReportNote> = if (count == 0) emptyList() else listOf(ReportNote(
        "EntityType tag membership",
        "Migrated $count native EntityType tag/set query call(s) with the original receiver and argument evaluated once in source order. " +
            "A source-hash-bound accessor reads the exact private builtInRegistryHolder field; the public virtual getter is not invoked. " +
            "Tag queries remain live holder tag tests, and HolderSet queries retain holder identity. Source/linked overrides and method references " +
            "need separate transports. Unknown runtime EntityType subclasses fail closed rather than losing old virtual dispatch; " +
            "native Mixin application still requires its own runtime gate."
    ))

    private fun resource(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
        .bufferedReader().use { it.readText() }

    companion object {
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private val QUERY_TYPES = setOf("net.minecraft.tags.TagKey", "net.minecraft.core.HolderSet")
        val names = listOf(ENTITY_TYPE, "is")
    }
}
