package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Transports source-owned 1.21.1 LivingEntity#actuallyHurt overrides without replacing their bodies.
 *
 * The target hook adds ServerLevel, hurtServer no longer reloads its damage local after the virtual hook, and 26.1.2
 * invokes onDamageTaken/Post outside the hook. A generated owner marker activates one hurtServer invocation frame only
 * when the migrated source body is actually entered. Descendants which override without calling super therefore retain
 * the native 26.1.2 sequence; descendants which call super activate the source sequence. Every original body/call node is
 * retained so actions planned by other families against those nodes remain attached.
 */
internal class Neo2612ActualHurt(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private data class Plan(
        val method: MethodDeclaration,
        val owner: ClassOrInterfaceDeclaration,
        val levelName: String,
        val invulnerabilityCalls: List<MethodCallExpr>,
        val forwardedCalls: MutableList<MethodCallExpr> = mutableListOf(),
        val containerExpression: MethodCallExpr,
        val captureBlock: BlockStmt,
        val captureAfter: Statement
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val headers = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val ownerId = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(ownerId)}.v2612.damage"
    private val bridge get() = "modporter\$${requireNotNull(ownerId).replace(Regex("[^A-Za-z0-9_]"), "_")}\$activateLegacyActuallyHurt"
    private var used = false

    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
        .bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    init {
        val plans = mutableListOf<Plan>()
        val delegated = IdentityHashMap<MethodDeclaration, MethodCallExpr>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "actuallyHurt" || method.parameters.size != 2 || method.isStatic) continue
            val resolved = try {
                method.resolve()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot classify two-argument actuallyHurt declaration: ${method.declarationAsString}", failure)
            }
            if (!legacySignature(resolved)) continue
            val resolvedOwner = try {
                resolved.declaringType()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot resolve actuallyHurt declaring type: ${method.declarationAsString}", failure)
            }
            if (!isA(resolvedOwner, LIVING_ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin LivingEntity#actuallyHurt overrides need target-body proof: ${method.declarationAsString}"
            }
            val declaration = method.parentNode.orElse(null)
            require(declaration is ClassOrInterfaceDeclaration && !declaration.isLocalClassDeclaration && named(method)) {
                "Legacy actuallyHurt needs a named non-local class owner: ${method.declarationAsString}"
            }
            require(!method.isPrivate && !method.isAbstract && !method.isNative && method.body.isPresent && method.type.isVoidType &&
                method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() && !method.receiverParameter.isPresent) {
                "Legacy actuallyHurt supports a concrete non-generic void override without a receiver or throws clause: ${method.declarationAsString}"
            }
            require(ownerId != null) { "Legacy actuallyHurt overrides need an owning mod id" }
            val targetHooks = resolvedOwner.allMethods.filter {
                it.name == "actuallyHurt" && parameters(it.declaration) == listOf(SERVER_LEVEL, DAMAGE_SOURCE, "float")
            }
            require(targetHooks.isEmpty()) {
                "${resolvedOwner.qualifiedName} already declares/inherits actuallyHurt(ServerLevel,DamageSource,float): " +
                    targetHooks.joinToString { it.declaration.qualifiedSignature }
            }
            require(resolvedOwner.allMethods.none { it.name == bridge }) {
                "${resolvedOwner.qualifiedName} already uses generated legacy-damage bridge $bridge"
            }

            val ownedCalls = method.findAll(MethodCallExpr::class.java).filter { owned(it, method) }
            val invulnerability = ownedCalls.filter { call ->
                if (call.nameAsString != "isInvulnerableTo" || call.arguments.size != 1) return@filter false
                val target = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify one-argument isInvulnerableTo call in legacy actuallyHurt: $call", failure)
                }
                parameters(target) == listOf(DAMAGE_SOURCE) && target.returnType.describe() == "boolean" &&
                    isA(target.declaringType(), LIVING_ENTITY)
            }
            // A pure forwarding override (or conditional single-branch armor-absorption wrapper like vanilla Wolf#actuallyHurt)
            // lets the superclass own all damage accounting without touching health or damageContainers directly.
            if (invulnerability.isEmpty()) {
                val bodyStmts = method.body.orElseThrow().statements
                val first = (bodyStmts.firstOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                fun singleSuperCall(stmt: Statement?): MethodCallExpr? = when (stmt) {
                    is ExpressionStmt -> stmt.expression as? MethodCallExpr
                    is BlockStmt -> (stmt.statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                    else -> null
                }
                val conditionalSuper = (bodyStmts.singleOrNull() as? com.github.javaparser.ast.stmt.IfStmt)?.let { ifStmt ->
                    val thenSuper = singleSuperCall(ifStmt.thenStmt)?.takeIf { it.nameAsString == "actuallyHurt" && it.scope.orElse(null)?.isSuperExpr == true }
                    val elseSuper = singleSuperCall(ifStmt.elseStmt.orElse(null))?.takeIf { it.nameAsString == "actuallyHurt" && it.scope.orElse(null)?.isSuperExpr == true }
                    when {
                        thenSuper != null && elseSuper == null -> thenSuper
                        elseSuper != null && thenSuper == null -> elseSuper
                        else -> null
                    }
                }
                val delegateCall = when {
                    first != null && first.nameAsString == "actuallyHurt" && first.scope.orElse(null)?.isSuperExpr == true -> first
                    conditionalSuper != null &&
                        ownedCalls.none { it.nameAsString in setOf("setHealth", "setAbsorptionAmount") } &&
                        method.findAll(NameExpr::class.java).none { it.nameAsString == "damageContainers" } &&
                        method.findAll(FieldAccessExpr::class.java).none { it.nameAsString == "damageContainers" } -> conditionalSuper
                    else -> null
                }
                if (delegateCall != null &&
                    delegateCall.arguments.map { (it as? NameExpr)?.nameAsString } == method.parameters.map { it.nameAsString } &&
                    ownedCalls.none { it.nameAsString in setOf("onLivingDamagePre", "onLivingDamagePost", "setNewDamage") } &&
                    ownedCalls.count { it.nameAsString == "actuallyHurt" } == 1) {
                    val target = Neo2612Resolution.method(delegateCall, types)
                    require(legacySignature(target) && isA(target.declaringType(), LIVING_ENTITY)) {
                        "Unbound damage delegation: $delegateCall"
                    }
                    val level = freshLevelName(method)
                    delegated[method] = delegateCall
                    add(unit) {
                        method.parameters.add(0, Parameter(StaticJavaParser.parseType(SERVER_LEVEL), level))
                        delegateCall.arguments.add(0, NameExpr(level))
                    }
                    continue
                }
            }
            require(invulnerability.isNotEmpty()) {
                "Legacy actuallyHurt has no source-bound LivingEntity#isInvulnerableTo(DamageSource) guard: ${method.declarationAsString}"
            }

            val pre = ownedCalls.filter { call ->
                call.nameAsString == "onLivingDamagePre" && exact(call, COMMON_HOOKS, listOf(LIVING_ENTITY, DAMAGE_CONTAINER), "float")
            }
            val post = ownedCalls.filter { call ->
                call.nameAsString == "onLivingDamagePost" && exact(call, COMMON_HOOKS, listOf(LIVING_ENTITY, DAMAGE_CONTAINER), "void")
            }
            require(pre.size == 1 && post.size == 1) {
                "Legacy actuallyHurt needs exactly one source Pre and one source Post hook: ${method.declarationAsString}"
            }
            val preContainer = directContainer(pre.single().getArgument(1))
                ?: throw IllegalArgumentException("Legacy damage Pre needs direct this.damageContainers.peek() binding: ${pre.single()}")
            val postContainer = directContainer(post.single().getArgument(1))
                ?: throw IllegalArgumentException("Legacy damage Post needs direct this.damageContainers.peek() binding: ${post.single()}")
            require(preContainer == postContainer) {
                "Legacy damage Pre/Post must use the same direct damage container: ${method.declarationAsString}"
            }
            val preValue = assignedName(pre.single())
                ?: throw IllegalArgumentException("Legacy damage Pre result needs a named local for the source final damage: ${pre.single()}")
            val postStatement = post.single().parentNode.orElse(null) as? ExpressionStmt
                ?: throw IllegalArgumentException("Legacy damage Post needs to be a direct expression statement of its source branch: ${post.single()}")
            require(postStatement.expression === post.single()) {
                "Legacy damage Post expression identity is not retained: ${post.single()}"
            }
            val postBlock = postStatement.parentNode.orElse(null) as? BlockStmt
                ?: throw IllegalArgumentException("Legacy damage Post needs a direct source block: ${post.single()}")
            val postIndex = postBlock.statements.indexOf(postStatement)
            val finalWrites = postBlock.statements.take(postIndex).mapNotNull { statement ->
                val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@mapNotNull null
                val receiver = call.scope.orElse(null)?.let(::directContainer) ?: return@mapNotNull null
                if (call.nameAsString == "setNewDamage" && call.arguments.size == 1 && receiver == preContainer &&
                    exact(call, DAMAGE_CONTAINER, listOf("float"), "void") &&
                    (call.getArgument(0) as? NameExpr)?.nameAsString == preValue) statement else null
            }
            val finalWrite = finalWrites.lastOrNull()
                ?: throw IllegalArgumentException("Legacy damage Post has no source final setNewDamage($preValue) on its Pre/Post container: ${post.single()}")
            require(before(pre.single(), finalWrite)) {
                "Legacy damage final container write must follow its source Pre hook: ${method.declarationAsString}"
            }
            plans += Plan(method, declaration, freshLevelName(method), invulnerability,
                containerExpression = preContainer, captureBlock = postBlock, captureAfter = finalWrite)
        }

        if (plans.isNotEmpty()) {
            require(!ClientContracts.isLibrary(project)) { "Library actuallyHurt overrides need an exported single-owner runtime contract" }
        }

        val byMethod = IdentityHashMap<MethodDeclaration, Plan>().apply { plans.forEach { put(it.method, it) } }
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "actuallyHurt" || call.arguments.size != 2) continue
                val target = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify two-argument actuallyHurt call: $call", failure)
                }
                if (!legacySignature(target) || !isA(target.declaringType(), LIVING_ENTITY)) continue
                val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    ?: throw IllegalArgumentException("A legacy actuallyHurt call outside a method has no proven ServerLevel: $call")
                if (delegated[caller] === call) continue
                val plan = byMethod[caller]
                    ?: throw IllegalArgumentException("A legacy actuallyHurt call outside a migrated override has no proven ServerLevel: $call")
                require(owned(call, caller)) { "A nested legacy actuallyHurt call has no source owner: $call" }
                plan.forwardedCalls += call
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != "actuallyHurt") continue
                val target = try {
                    reference.resolve()
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify actuallyHurt method reference: $reference", failure)
                }
                if (legacySignature(target) && isA(target.declaringType(), LIVING_ENTITY)) {
                    throw IllegalArgumentException("Legacy actuallyHurt method references need an explicit captured ServerLevel: $reference")
                }
            }
        }

        for (plan in plans) {
            val unit = plan.method.findCompilationUnit().orElseThrow()
            used = true
            add(unit) {
                plan.method.parameters.add(0, Parameter(StaticJavaParser.parseType(SERVER_LEVEL), plan.levelName))
                plan.invulnerabilityCalls.forEach { it.arguments.add(0, NameExpr(plan.levelName)) }
                plan.forwardedCalls.forEach { it.arguments.add(0, NameExpr(plan.levelName)) }
                plan.method.body.orElseThrow().statements.addFirst(ExpressionStmt(
                    MethodCallExpr(ThisExpr(), bridge).addArgument(plan.containerExpression.clone())
                ))
                plan.captureBlock.statements.addAfter(
                    ExpressionStmt(MethodCallExpr(plan.containerExpression.clone(), "captureInflictedDamage")),
                    plan.captureAfter
                )
            }
            headers.getOrPut(unit) { mutableListOf() } += plan.owner
            late.getOrPut(unit) { mutableListOf() } += {
                plan.owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyActualHurt"))
            }
        }

        if (used) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyActualHurtMixin",
                source = resource("LegacyActualHurtMixin.java.template")
                    .replace("@FRAMES@", "$pkg.LegacyActualHurtFrames")
                    .replace("@PREFIX@", "modporter\$${requireNotNull(ownerId).replace(Regex("[^A-Za-z0-9_]"), "_")}\$actualHurt"),
                target = LIVING_ENTITY,
                targetSource = TARGET_SOURCE,
                targetSourceSha256 = TARGET_SOURCE_SHA256,
                family = "legacy source actuallyHurt damage sequence"
            ))
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()
    fun printed(unit: CompilationUnit, text: String): String = headers[unit].orEmpty()
        .sortedBy { type -> generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count() }
        .fold(text) { current, type -> Neo2612PrintedSource.classHeader(type, current) }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else listOf("LegacyActualHurt", "LegacyActualHurtFrames").associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to resource("$name.java.template")
            .replace("@PACKAGE@", pkg)
            .replace("@BRIDGE@", bridge)
    }

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(
        ReportNote(
            "Legacy actuallyHurt",
            "Source-owned actuallyHurt runs in the 26.1.2 hurtServer frame with its body and call nodes retained. " +
                "The final container value is reloaded after native lastHurt bookkeeping; source Pre/Post placement, inflicted-damage capture, " +
                "and pre-block/final advancement amounts are retained without duplicate target outer hooks. 26.1.2 blocking, death, sound, " +
                "knockback and totem behavior outside the source hook remains target platform behavior."
        )
    )

    private fun exact(call: MethodCallExpr, owner: String, parameterTypes: List<String>, result: String): Boolean {
        val method = Neo2612Resolution.method(call, types)
        return method.declaringType().qualifiedName == owner && parameters(method) == parameterTypes &&
            method.returnType.describe() == result
    }

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }

    private fun legacySignature(method: ResolvedMethodDeclaration): Boolean = method.name == "actuallyHurt" &&
        parameters(method) == listOf(DAMAGE_SOURCE, "float") && method.returnType.describe() == "void"

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun directContainer(expression: Expression): MethodCallExpr? {
        val call = expression as? MethodCallExpr ?: return null
        if (call.nameAsString != "peek" || call.arguments.isNotEmpty()) return null
        val scope = call.scope.orElse(null) as? FieldAccessExpr ?: return null
        if (scope.nameAsString != "damageContainers" || scope.scope !is ThisExpr) return null
        val resolvedType = runCatching { call.calculateResolvedType().erasure().describe() }.getOrNull()
        return call.takeIf { resolvedType == DAMAGE_CONTAINER }
    }

    private fun assignedName(call: MethodCallExpr): String? {
        val parent = call.parentNode.orElse(null)
        return when {
            parent is AssignExpr && parent.value === call && parent.target is NameExpr -> parent.target.asNameExpr().nameAsString
            parent is com.github.javaparser.ast.body.VariableDeclarator && parent.initializer.orElse(null) === call -> parent.nameAsString
            else -> null
        }
    }

    private fun before(node: Node, statement: Statement): Boolean {
        val left = node.range.orElse(null) ?: return true
        val right = statement.range.orElse(null) ?: return true
        return left.end.isBefore(right.begin)
    }

    private fun freshLevelName(method: MethodDeclaration): String {
        val used = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        if ("serverLevel" !in used) return "serverLevel"
        var suffix = 2
        while ("serverLevel$suffix" in used) suffix++
        return "serverLevel$suffix"
    }

    private fun owned(node: Node, method: MethodDeclaration): Boolean {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null && current !== method) {
            if (current is MethodDeclaration || current is TypeDeclaration<*> ||
                current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            current = current.parentNode.orElse(null)
        }
        return current === method
    }

    private fun named(method: MethodDeclaration): Boolean {
        var current: Node? = method.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            if (current is ClassOrInterfaceDeclaration && current.isLocalClassDeclaration) return false
            current = current.parentNode.orElse(null)
        }
        return true
    }

    private companion object {
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        const val DAMAGE_CONTAINER = "net.neoforged.neoforge.common.damagesource.DamageContainer"
        const val COMMON_HOOKS = "net.neoforged.neoforge.common.CommonHooks"
        const val TARGET_SOURCE = "net/minecraft/world/entity/LivingEntity.java"
        const val TARGET_SOURCE_SHA256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
    }
}
