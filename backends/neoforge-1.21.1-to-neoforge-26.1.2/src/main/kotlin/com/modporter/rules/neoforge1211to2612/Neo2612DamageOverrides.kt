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
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.util.Collections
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
        data class GuardedServer(
            val top: IfStmt,
            val middle: IfStmt,
            val serverCondition: Expression?,
            val server: BlockStmt,
            override val client: BlockStmt
        ) : Shape
        data class DualSideBridge(
            override val client: BlockStmt,
            val superHurtCalls: Set<MethodCallExpr>,
            val otherHurtCalls: Set<MethodCallExpr>,
            val invulnCalls: Set<MethodCallExpr>,
            val serverIfs: Set<IfStmt>
        ) : Shape
    }
    private data class InvulnerabilityCall(val call: MethodCallExpr, val living: Boolean, val needsAccessor: Boolean = false)
    private data class Plan(
        val method: MethodDeclaration,
        val owner: ClassOrInterfaceDeclaration,
        val shape: Shape,
        val levelName: String,
        val rewrites: List<MethodCallExpr>,
        val invulnerability: List<InvulnerabilityCall>,
        val parameters: List<Parameter>,
        var invulnAccessor: String? = null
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
            val shape = shape(method, resolvedOwner, unit)
            val levelName = freshLevelName(method)
            val body = method.body.orElseThrow()
            val server = when (shape) {
                is Shape.ClientGuard -> shape.server
                is Shape.GuardedServer -> shape.server
                is Shape.IncomingEvent, is Shape.DualSideBridge -> body
                else -> null
            }
            val rewrites = server?.let { rewrites(it, method, superOnly = shape is Shape.DualSideBridge) }.orEmpty()
            val invulnerabilityRoot = if (shape is Shape.GuardedServer) body else (server ?: body)
            val invulnerability = invulnerabilityCalls(
                invulnerabilityRoot,
                method,
                shape is Shape.Shared
            )
            rewrites.forEach { transportedCalls[it] = true }
            if (shape is Shape.IncomingEvent || shape is Shape.DualSideBridge) {
                requireNotNull(clientAmount) { "Client damage amount transport requires an owning mod" }
                    .add(unit, owner, resolvedOwner)
            }
            plans += Plan(method, owner, shape, levelName, rewrites, invulnerability, method.parameters.map { it.clone() })
        }
        val needsInvulnAccessor = plans.any { plan ->
            plan.invulnerability.any { it.needsAccessor } ||
                (plan.shape as? Shape.DualSideBridge)?.invulnCalls?.any { !isSelfOrSuperScope(it) } == true
        }
        val invulnAccessor = if (needsInvulnAccessor) {
            requireNotNull(clientAmount) { "External Entity#isInvulnerableToBase transport requires an owning mod" }
                .requireInvulnerabilityAccessor()
        } else null
        for (plan in plans) {
            plan.invulnAccessor = invulnAccessor
            val unit = plan.method.findCompilationUnit().orElseThrow()
            actions.getOrPut(unit) { mutableListOf() } += { apply(plan) }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    /** True only for an original call node captured for transport inside a proven server override body. */
    fun owns(call: MethodCallExpr): Boolean = transportedCalls.containsKey(call)

    private fun apply(plan: Plan) {
        val bridgeBody = (plan.shape as? Shape.DualSideBridge)?.let {
            buildDualSideBridgeBody(plan.method.body.orElseThrow(), it, plan.invulnAccessor)
        }
        for (call in plan.rewrites) {
            call.setName("hurtServer")
            call.arguments.add(0, StaticJavaParser.parseExpression(plan.levelName))
        }
        for ((call, living, needsAccessor) in plan.invulnerability) {
            when {
                living -> call.arguments.addFirst(NameExpr(plan.levelName))
                needsAccessor -> rewriteToInvulnAccessor(call, requireNotNull(plan.invulnAccessor))
                else -> call.setName("isInvulnerableToBase")
            }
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
            is Shape.Constant, is Shape.IncomingEvent, is Shape.DualSideBridge -> null
            is Shape.ClientGuard -> {
                shape.split.setThenStmt(BlockStmt())
                shape.split.removeElseStmt()
                preservingBody(shape.server, shape.discardedComments)
            }
            is Shape.GuardedServer -> {
                if (shape.serverCondition != null) {
                    shape.middle.setCondition(shape.serverCondition.clone())
                } else {
                    shape.top.setElseStmt(shape.middle.thenStmt.clone())
                }
                null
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
        } else if (plan.shape is Shape.DualSideBridge) {
            val bridgeMethod = hook(plan, requireNotNull(clientAmount).bridge, checkNotNull(bridgeBody))
            plan.parameters.forEach { bridgeMethod.addParameter(it.clone()) }
            plan.owner.members.add(at + 2, bridgeMethod)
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

    private fun shape(method: MethodDeclaration, owner: ResolvedReferenceTypeDeclaration, unit: CompilationUnit): Shape {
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
        guardedServerShape(method, body)?.let { return it }
        val singleIf = body.statements.singleOrNull() as? IfStmt
        if (singleIf != null && clientCondition(singleIf.condition)) {
            val client = block(singleIf.thenStmt)
            require(client != null && constantFalse(client)) {
                "Entity#hurt client branch must be the effect-free constant return false body: ${method.declarationAsString}"
            }
            val server = singleIf.elseStmt.map(::block).orElse(null)
            require(server != null) {
                "Entity#hurt client guard needs one explicit stable server block: ${method.declarationAsString}"
            }
            return Shape.ClientGuard(singleIf, client, server, discardedComments(body, client, server))
        }
        if (clientAmount?.supports(unit) == true) {
            return dualSideBridgeShape(method, body, clientAmount.bridge)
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

    private fun isServerOnlyCondition(raw: Expression): Boolean {
        val expr = unwrap(raw)
        if (expr is UnaryExpr && expr.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            val inner = unwrap(expr.expression)
            if (clientCondition(inner)) return true
            val call = inner as? MethodCallExpr ?: return false
            if (call.nameAsString == "isClientSide" && call.arguments.isEmpty() &&
                runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == LEVEL) {
                return true
            }
        }
        if (expr is com.github.javaparser.ast.expr.InstanceOfExpr) {
            val targetType = runCatching { expr.type.resolve().describe() }.getOrNull()
            if (targetType == SERVER_LEVEL || targetType == SERVER_PLAYER) return true
        }
        if (expr is BinaryExpr && expr.operator == BinaryExpr.Operator.AND) {
            return isServerOnlyCondition(expr.left) || isServerOnlyCondition(expr.right)
        }
        return false
    }

    private fun dualSideBridgeShape(method: MethodDeclaration, originalBody: BlockStmt, bridgeName: String): Shape.DualSideBridge {
        val hurtRewrites = identitySet<MethodCallExpr>()
        val superHurtCalls = identitySet<MethodCallExpr>()
        val invulnRewrites = identitySet<MethodCallExpr>()
        for (call in originalBody.findAll(MethodCallExpr::class.java)) {
            if (!owned(call, method)) continue
            if (call.nameAsString == "hurt" && call.arguments.size == 2) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (hurtSignature(resolved) && isA(resolved.declaringType(), ENTITY)) {
                    if (call.scope.orElse(null) is SuperExpr) superHurtCalls += call else hurtRewrites += call
                }
            } else if (call.nameAsString == "isInvulnerableTo" && call.arguments.size == 1) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                val ownerType = resolved.declaringType()
                if (resolved.getParam(0).type.erasure().describe() == DAMAGE_SOURCE &&
                    (ownerType.qualifiedName == ENTITY || isA(ownerType, LIVING_ENTITY))) {
                    invulnRewrites += call
                }
            }
        }
        val serverIfs = identitySet<IfStmt>()
        for (ifStmt in originalBody.findAll(IfStmt::class.java)) {
            if (isServerOnlyCondition(ifStmt.condition)) serverIfs += ifStmt
        }
        val sourceParam = method.getParameter(0).nameAsString
        val client = StaticJavaParser.parseBlock("{ return this.$bridgeName($sourceParam, 0.0F); }")
        return Shape.DualSideBridge(client, superHurtCalls, hurtRewrites, invulnRewrites, serverIfs)
    }

    private fun buildDualSideBridgeBody(originalBody: BlockStmt, shape: Shape.DualSideBridge, invulnAccessor: String?): BlockStmt {
        val origCalls = originalBody.findAll(MethodCallExpr::class.java)
        val origIfs = originalBody.findAll(IfStmt::class.java)
        val superIndices = origCalls.withIndex().filter { it.value in shape.superHurtCalls }.map { it.index }.toSet()
        val otherHurtIndices = origCalls.withIndex().filter { it.value in shape.otherHurtCalls }.map { it.index }.toSet()
        val invulnIndices = origCalls.withIndex().filter { it.value in shape.invulnCalls }.map { it.index }.toSet()
        val serverIfIndices = origIfs.withIndex().filter { it.value in shape.serverIfs }.map { it.index }.toSet()

        val clone = originalBody.clone()
        val cloneCalls = clone.findAll(MethodCallExpr::class.java)
        val cloneIfs = clone.findAll(IfStmt::class.java)
        for (idx in superIndices) {
            val c = cloneCalls[idx]
            c.setName("hurtClient")
            c.arguments.removeAt(1)
        }
        for (idx in otherHurtIndices) {
            cloneCalls[idx].setName("hurtOrSimulate")
        }
        for (idx in invulnIndices) {
            val c = cloneCalls[idx]
            if (isSelfOrSuperScope(c)) {
                c.setName("isInvulnerableToBase")
            } else {
                rewriteToInvulnAccessor(c, requireNotNull(invulnAccessor))
            }
        }
        // Prune server-only IfStmts bottom-up so inner statements are preserved before outer removal
        for (idx in serverIfIndices.sortedDescending()) {
            val ifStmt = cloneIfs[idx]
            if (!ifStmt.parentNode.isPresent) continue
            val replacement = ifStmt.elseStmt.orElse(null)
            if (replacement != null) {
                ifStmt.replace(replacement.clone())
            } else {
                ifStmt.remove()
            }
        }
        clone.allContainedComments.forEach { it.remove() }
        return com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
        ).parseBlock(clone.toString()).result.orElseThrow()
    }

    private fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())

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

    private fun negatedClientCondition(raw: Expression): Boolean {
        val unary = unwrap(raw) as? UnaryExpr ?: return false
        return unary.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && clientCondition(unary.expression)
    }

    private fun guardedServerShape(method: MethodDeclaration, body: BlockStmt): Shape.GuardedServer? {
        if (body.statements.size != 1) return null
        val top = body.getStatement(0) as? IfStmt ?: return null
        val topThen = block(top.thenStmt)?.let(::constantFalse) == true || isFalseReturn(top.thenStmt)
        if (!topThen) return null
        val invuln = unwrap(top.condition) as? MethodCallExpr ?: return null
        if (invuln.nameAsString != "isInvulnerableTo" || invuln.arguments.size != 1) return null
        if (!invuln.scope.map { it is ThisExpr && it.typeName.isEmpty }.orElse(true)) return null
        if ((invuln.getArgument(0) as? NameExpr)?.nameAsString != method.getParameter(0).nameAsString) return null
        val invulnResolved = runCatching { Neo2612Resolution.method(invuln, types) }.getOrNull() ?: return null
        if (invulnResolved.declaringType().qualifiedName != ENTITY) return null
        val middle = top.elseStmt.orElse(null) as? IfStmt ?: return null
        val cond = unwrap(middle.condition)
        val extraCond: Expression? = when {
            negatedClientCondition(cond) -> null
            cond is BinaryExpr && cond.operator == BinaryExpr.Operator.AND && negatedClientCondition(cond.left) -> cond.right
            else -> return null
        }
        val amountName = method.getParameter(1).nameAsString
        if (extraCond != null && (
                extraCond.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).isNotEmpty() ||
                extraCond.findAll(NameExpr::class.java).any { it.nameAsString == amountName } ||
                extraCond.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("hurt", "hurtServer") }
            )) return null
        val server = block(middle.thenStmt) ?: return null
        val elseStmt = middle.elseStmt.orElse(null) ?: return null
        val pureElse = isBooleanReturn(elseStmt) || block(elseStmt)?.let { b -> b.statements.size == 1 && isBooleanReturn(b.getStatement(0)) } == true
        if (!pureElse) return null
        val clientInvuln = invuln.clone().apply { setName("isInvulnerableToBase") }
        val client = BlockStmt().addStatement(IfStmt(clientInvuln, BlockStmt().addStatement("return false;"), elseStmt.clone()))
        return Shape.GuardedServer(top, middle, extraCond, server, client)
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

    private fun isSelfOrSuperScope(call: MethodCallExpr): Boolean = call.scope.map {
        (it is ThisExpr && it.typeName.isEmpty) || (it is SuperExpr && it.typeName.isEmpty)
    }.orElse(true)

    private fun rewriteToInvulnAccessor(call: MethodCallExpr, accessor: String) {
        val receiver = call.scope.orElseThrow().clone()
        val arg = call.getArgument(0).clone()
        call.setScope(StaticJavaParser.parseExpression("(($accessor) (Object) ($receiver))"))
        call.setName("modporter\$damage\$isInvulnerableToBase")
        call.arguments.clear()
        call.addArgument(arg)
    }

    private fun invulnerabilityCalls(body: BlockStmt, method: MethodDeclaration, shared: Boolean): List<InvulnerabilityCall> =
        body.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            if (call.nameAsString != "isInvulnerableTo" || call.arguments.size != 1 || !owned(call, method)) return@mapNotNull null
            val target = Neo2612Resolution.method(call, types)
            val ownerType = target.declaringType()
            val owner = ownerType.qualifiedName
            if (target.getParam(0).type.erasure().describe() != DAMAGE_SOURCE || !isA(ownerType, ENTITY)) return@mapNotNull null
            val living = isA(ownerType, LIVING_ENTITY)
            val plainEntity = owner == ENTITY
            val self = isSelfOrSuperScope(call)
            require((plainEntity && (self || clientAmount != null)) || (!shared && living)) {
                "Entity#hurt invulnerability needs the proven base or server predicate: $call"
            }
            InvulnerabilityCall(call, living = living, needsAccessor = plainEntity && !self)
        }

    private fun rewrites(server: BlockStmt, method: MethodDeclaration, superOnly: Boolean = false): List<MethodCallExpr> {
        val result = mutableListOf<MethodCallExpr>()
        for (call in server.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "hurt" || call.arguments.size != 2 || !owned(call, method)) continue
            if (superOnly && call.scope.orElse(null) !is SuperExpr) continue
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

    private fun isFalseReturn(statement: Statement): Boolean =
        statement is ReturnStmt && statement.expression.map { it.isBooleanLiteralExpr && !it.asBooleanLiteralExpr().value }.orElse(false)

    private fun isBooleanReturn(statement: Statement): Boolean =
        statement is ReturnStmt && statement.expression.map { it.isBooleanLiteralExpr }.orElse(false)

    private fun block(statement: Statement): BlockStmt? =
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
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        private val HOOK_NAMES = setOf("hurtServer", "hurtClient")
    }
}
