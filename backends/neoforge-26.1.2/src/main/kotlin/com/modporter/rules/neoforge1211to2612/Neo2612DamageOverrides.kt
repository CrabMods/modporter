package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.comments.Comment
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.util.IdentityHashMap

/**
 * Transports project `Entity#hurt(DamageSource, float)` overrides to the 26.1.2 split damage hooks.
 *
 * Source 1.21.1 called the boolean override on both logical sides. Target 26.1.2 made `Entity#hurt` final and void;
 * its virtual contract is `hurtServer(ServerLevel, DamageSource, float)` plus `hurtClient(DamageSource)`. This planner is
 * supports constant false, an explicit server-only branch, a shared amount-independent body, and a source
 * incoming-damage event before an early client return. The last shape uses the amount from native dispatch.
 *
 * For the guarded shape, the original server and client blocks are moved without cloning, so independently planned
 * edits keep their node identities. Calls bound to a source Entity hierarchy `hurt(DamageSource, float)`
 * inside that owned block become `hurtServer(level, source, amount)`, including `super.hurt`; receiver, source and
 * amount expressions therefore remain single-evaluation and in their original order.
 */
internal class Neo2612DamageOverrides(
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val clientAmount: Neo2612ClientDamageAmount? = null
) {
    private sealed interface Shape {
        val client: BlockStmt

        data class Constant(override val client: BlockStmt) : Shape
        data class Shared(override val client: BlockStmt, val helper: String) : Shape
        data class IncomingEvent(override val client: BlockStmt, val eventGuard: IfStmt) : Shape
        data class ClientGuard(
            val split: IfStmt,
            override val client: BlockStmt,
            val server: BlockStmt,
            val discardedComments: List<Comment>
        ) : Shape
    }
    private data class InvulnerabilityCall(val call: MethodCallExpr, val living: Boolean)
    private data class Plan(
        val method: MethodDeclaration,
        val owner: ClassOrInterfaceDeclaration,
        val shape: Shape,
        val levelName: String,
        val rewrites: List<MethodCallExpr>,
        val invulnerability: List<InvulnerabilityCall>,
        val parameters: List<Parameter>
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val transportedCalls = IdentityHashMap<MethodCallExpr, Boolean>()

    init {
        val plans = mutableListOf<Plan>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "hurt" || method.parameters.size != 2 || method.isStatic) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (!hurtSignature(resolved)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin Entity#hurt overrides need source-bound @Overwrite/target-body proof and are not handled by the ordinary project damage rule: ${method.declarationAsString}"
            }
            val resolvedOwner = runCatching { resolved.declaringType() }.getOrNull() ?: continue
            if (!isA(resolvedOwner, ENTITY)) continue
            val owner = method.parentNode.orElse(null)
            require(owner is ClassOrInterfaceDeclaration && !owner.isLocalClassDeclaration && named(method)) {
                "An anonymous or local Entity#hurt override cannot be split into named 26.1.2 damage hooks: ${method.declarationAsString}"
            }
            require(method.isPublic && !method.isAbstract && !method.isNative && method.body.isPresent &&
                method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() && !method.receiverParameter.isPresent) {
                "Entity#hurt transport supports a public concrete non-generic method without a receiver or throws clause: ${method.declarationAsString}"
            }
            val hooks = runCatching { resolvedOwner.allMethods.filter { it.name in HOOK_NAMES }.map { it.declaration.qualifiedSignature }.distinct() }
                .getOrElse { throw IllegalArgumentException("Cannot prove existing damage hooks for ${resolvedOwner.qualifiedName}: ${it.message}", it) }
            require(hooks.isEmpty()) {
                "${resolvedOwner.qualifiedName} already has a source/project ${HOOK_NAMES.joinToString("/")} hook; splitting hurt would silently replace one side: ${hooks.joinToString()}"
            }
            val shape = shape(method, resolvedOwner)
            val levelName = freshLevelName(method)
            val body = method.body.orElseThrow()
            val server = when (shape) {
                is Shape.ClientGuard -> shape.server
                is Shape.IncomingEvent -> body
                else -> null
            }
            val rewrites = server?.let { rewrites(it, method) }.orEmpty()
            val invulnerability = invulnerabilityCalls(server ?: body, method, shape is Shape.Shared)
            rewrites.forEach { transportedCalls[it] = true }
            if (shape is Shape.IncomingEvent) requireNotNull(clientAmount) { "Client damage amount transport requires an owning mod" }
                .add(unit, owner, resolvedOwner)
            plans += Plan(method, owner, shape, levelName, rewrites, invulnerability, method.parameters.map { it.clone() })
        }
        for (plan in plans) {
            val unit = plan.method.findCompilationUnit().orElseThrow()
            actions.getOrPut(unit) { mutableListOf() } += { apply(plan) }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    /** True only for an original call node captured for transport inside a proven server override body. */
    fun owns(call: MethodCallExpr): Boolean = transportedCalls.containsKey(call)

    private fun apply(plan: Plan) {
        for (call in plan.rewrites) {
            call.setName("hurtServer")
            call.arguments.add(0, StaticJavaParser.parseExpression(plan.levelName))
        }
        for ((call, living) in plan.invulnerability) {
            if (living) call.arguments.addFirst(NameExpr(plan.levelName))
            else call.setName("isInvulnerableToBase")
        }
        val at = plan.owner.members.indexOf(plan.method)
        require(at >= 0) { "Damage override left its declaring class before application: ${plan.method.declarationAsString}" }
        val level = Parameter(StaticJavaParser.parseType(SERVER_LEVEL), plan.levelName)
        if (plan.shape is Shape.Shared) {
            val server = hook(plan, "hurtServer", plan.shape.client.clone())
            val client = clientHook(plan)
            server.parameters.add(level)
            plan.parameters.forEach { server.addParameter(it.clone()) }
            plan.method.setName(plan.shape.helper)
            plan.method.setPrivate(true)
            plan.method.setPublic(false)
            plan.method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            plan.method.parameters.removeAt(1)
            plan.owner.members.add(at + 1, server)
            plan.owner.members.add(at + 2, client)
            return
        }
        val serverBody = when (val shape = plan.shape) {
            is Shape.Constant, is Shape.IncomingEvent -> null
            is Shape.ClientGuard -> {
                shape.split.setThenStmt(BlockStmt())
                shape.split.removeElseStmt()
                preservingBody(shape.server, shape.discardedComments)
            }
            is Shape.Shared -> error("Shared damage body already transported")
        }
        plan.method.setName("hurtServer")
        plan.method.parameters.add(0, level)
        if (serverBody != null) plan.method.setBody(serverBody)
        plan.owner.members.add(at + 1, clientHook(plan))
        if (plan.shape is Shape.IncomingEvent) {
            val clientGuard = plan.shape.eventGuard.clone()
            clientGuard.removeComment()
            clientGuard.allContainedComments.forEach { it.remove() }
            val eventBody = BlockStmt().addStatement(clientGuard).addStatement("return false;")
            val event = hook(plan, requireNotNull(clientAmount).bridge, eventBody)
            plan.parameters.forEach { event.addParameter(it.clone()) }
            plan.owner.members.add(at + 2, event)
        }
    }

    private fun clientHook(plan: Plan): MethodDeclaration = hook(plan, "hurtClient", plan.shape.client)
        .addParameter(plan.parameters.first().clone())

    private fun hook(plan: Plan, name: String, body: BlockStmt): MethodDeclaration = MethodDeclaration().also { client ->
        client.setModifiers(NodeList(plan.method.modifiers.map { it.clone() }))
        client.setAnnotations(NodeList(plan.method.annotations.map { it.clone() }))
        if (client.annotations.none { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) client.addMarkerAnnotation("Override")
        client.setType(plan.method.type.clone())
        client.setName(name)
        client.setBody(body)
    }

    private fun shape(method: MethodDeclaration, owner: ResolvedReferenceTypeDeclaration): Shape {
        val body = method.body.orElseThrow()
        if (constantFalse(body)) return Shape.Constant(body.clone())
        val incoming = body.statements.getOrNull(0) as? IfStmt
        val earlyExit = body.statements.getOrNull(1) as? IfStmt
        if (incoming != null && earlyExit != null && returnsFalse(incoming) && returnsFalse(earlyExit) &&
            clientFirst(earlyExit.condition) && incomingEvent(incoming.condition, method)) {
            return Shape.IncomingEvent(StaticJavaParser.parseBlock("{ return false; }"), incoming)
        }
        val amount = method.getParameter(1).nameAsString
        if (body.findAll(NameExpr::class.java).none { it.nameAsString == amount }) {
            val helper = "modporterHurtWithoutAmount"
            require(owner.allMethods.none { it.name == helper }) { "${owner.qualifiedName} already uses $helper" }
            val source = method.getParameter(0).nameAsString
            return Shape.Shared(StaticJavaParser.parseBlock("{ return this.$helper($source); }"), helper)
        }
        require(body.statements.size == 1 && body.getStatement(0).isIfStmt) {
            "Entity#hurt override has client or amount effects outside the supported client guard: ${method.declarationAsString}"
        }
        val split = body.getStatement(0).asIfStmt()
        require(clientCondition(split.condition)) {
            "Entity#hurt override does not use the source-bound this.level().isClientSide client guard: ${method.declarationAsString}"
        }
        val client = block(split.thenStmt)
        require(client != null && constantFalse(client)) {
            "Entity#hurt client branch must be the effect-free constant return false body: ${method.declarationAsString}"
        }
        val server = split.elseStmt.map(::block).orElse(null)
        require(server != null) {
            "Entity#hurt client guard needs one explicit stable server block: ${method.declarationAsString}"
        }
        return Shape.ClientGuard(split, client, server, discardedComments(body, client, server))
    }

    private fun clientCondition(raw: Expression): Boolean {
        val condition = unwrap(raw) as? FieldAccessExpr ?: return false
        if (condition.nameAsString != "isClientSide") return false
        val level = unwrap(condition.scope) as? MethodCallExpr ?: return false
        if (level.nameAsString != "level" || level.arguments.isNotEmpty()) return false
        if (level.scope.map { (unwrap(it) as? ThisExpr)?.typeName?.isEmpty != true }.orElse(false)) return false
        val method = runCatching { Neo2612Resolution.method(level, types) }.getOrNull() ?: return false
        if (method.numberOfParams != 0 || method.declaringType().qualifiedName != ENTITY) return false
        val field = runCatching { condition.resolve() }.getOrNull() ?: return false
        return field.isField && field.name == "isClientSide" && field.asField().declaringType().qualifiedName == LEVEL
    }

    private fun clientFirst(condition: Expression): Boolean {
        val expression = unwrap(condition)
        return clientCondition(expression) || expression is BinaryExpr && expression.operator == BinaryExpr.Operator.OR &&
            clientFirst(expression.left)
    }

    private fun returnsFalse(statement: IfStmt): Boolean = statement.elseStmt.isEmpty &&
        (block(statement.thenStmt)?.let(::constantFalse) ?: isFalseReturn(statement.thenStmt))

    private fun incomingEvent(condition: Expression, method: MethodDeclaration): Boolean {
        val canceled = unwrap(condition) as? MethodCallExpr ?: return false
        if (canceled.nameAsString != "isCanceled" || canceled.arguments.isNotEmpty()) return false
        val post = canceled.scope.orElse(null) as? MethodCallExpr ?: return false
        if (post.nameAsString != "post" || post.arguments.size != 1) return false
        val event = post.getArgument(0) as? ObjectCreationExpr ?: return false
        if (event.arguments.size != 2 || event.anonymousClassBody.isPresent ||
            (event.getArgument(0) as? ThisExpr)?.typeName?.isEmpty != true) return false
        val damage = event.getArgument(1) as? ObjectCreationExpr ?: return false
        if (damage.arguments.size != 2 || damage.anonymousClassBody.isPresent ||
            damage.arguments.map { (it as? NameExpr)?.nameAsString } != method.parameters.map { it.nameAsString }) return false
        val bus = post.scope.orElse(null) as? FieldAccessExpr ?: return false
        return bus.nameAsString == "EVENT_BUS" && bus.resolve().asField().declaringType().qualifiedName ==
            "net.neoforged.neoforge.common.NeoForge" &&
            event.resolve().declaringType().qualifiedName == "net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent" &&
            damage.resolve().declaringType().qualifiedName == "net.neoforged.neoforge.common.damagesource.DamageContainer"
    }

    private fun invulnerabilityCalls(body: BlockStmt, method: MethodDeclaration, shared: Boolean): List<InvulnerabilityCall> =
        body.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            if (call.nameAsString != "isInvulnerableTo" || call.arguments.size != 1 || !owned(call, method)) return@mapNotNull null
            val target = Neo2612Resolution.method(call, types)
            val owner = target.declaringType().qualifiedName
            if (target.getParam(0).type.erasure().describe() != DAMAGE_SOURCE || !isA(target.declaringType(), ENTITY)) return@mapNotNull null
            require(call.scope.map { it is ThisExpr && it.typeName.isEmpty }.orElse(true) &&
                (owner == ENTITY || !shared && owner == LIVING_ENTITY)) {
                "Entity#hurt invulnerability needs the proven base or server predicate: $call"
            }
            InvulnerabilityCall(call, owner == LIVING_ENTITY)
        }

    private fun rewrites(server: BlockStmt, method: MethodDeclaration): List<MethodCallExpr> {
        val result = mutableListOf<MethodCallExpr>()
        for (call in server.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "hurt" || call.arguments.size != 2 || !owned(call, method)) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrElse {
                throw IllegalArgumentException("Cannot prove whether server-body hurt call is the source Entity contract: $call", it)
            }
            if (hurtSignature(resolved) && isA(resolved.declaringType(), ENTITY)) result += call
        }
        return result
    }

    private fun discardedComments(body: BlockStmt, client: BlockStmt, server: BlockStmt): List<Comment> {
        val retained = IdentityHashMap<Comment, Boolean>()
        client.allContainedComments.forEach { retained[it] = true }
        server.allContainedComments.forEach { retained[it] = true }
        return body.allContainedComments.filterNot(retained::containsKey).sortedWith(compareBy<Comment>(
            { it.range.map { range -> range.begin.line }.orElse(Int.MAX_VALUE) },
            { it.range.map { range -> range.begin.column }.orElse(Int.MAX_VALUE) }
        ))
    }

    /**
     * Keep comments discarded with the old guard inside the transported server body. Attaching clones to the first
     * retained statement makes the lexical observer print them in their original discarded-comment order; production still runs
     * Neo2612PrintedSource restoration and semantic verification as a fail-closed backstop.
     */
    private fun preservingBody(original: BlockStmt, comments: List<Comment>): BlockStmt {
        if (comments.isEmpty()) return original
        require(original.statements.isNotEmpty()) {
            "Entity#hurt server block has discarded comments but no retained statement to anchor them"
        }
        val anchor = original.getStatement(0)
        comments.forEach { anchor.addOrphanComment(it.clone()) }
        return original
    }

    private fun constantFalse(block: BlockStmt): Boolean = block.statements.size == 1 && isFalseReturn(block.getStatement(0))

    private fun isFalseReturn(statement: com.github.javaparser.ast.stmt.Statement): Boolean =
        statement is ReturnStmt && statement.expression.map { it.isBooleanLiteralExpr && !it.asBooleanLiteralExpr().value }.orElse(false)

    private fun block(statement: com.github.javaparser.ast.stmt.Statement): BlockStmt? =
        if (statement.isBlockStmt) statement.asBlockStmt() else null

    private tailrec fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression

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

    private fun hurtSignature(method: ResolvedMethodDeclaration): Boolean = method.numberOfParams == 2 &&
        runCatching { method.returnType.describe() }.getOrNull() == "boolean" &&
        runCatching { method.getParam(0).type.erasure().describe() }.getOrNull() == DAMAGE_SOURCE &&
        runCatching { method.getParam(1).type.erasure().describe() }.getOrNull() == "float"

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        private val HOOK_NAMES = setOf("hurtServer", "hurtClient")
    }
}
