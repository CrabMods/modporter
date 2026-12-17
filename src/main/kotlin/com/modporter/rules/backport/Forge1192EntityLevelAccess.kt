package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Restore the old Entity world accessor and preserve the original static Level type. */
internal object Forge1192EntityLevelAccess : Pass {
    override val name = "Forge 1.19.2 native Entity level access"
    override val order = 43

    private const val ID = "forge1192-entity-level-access"
    override val registeredRuleIds = setOf(ID)
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
    private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
    private const val CAT = "net.minecraft.world.entity.animal.Cat"
    private const val DRAGON = "net.minecraft.world.entity.boss.enderdragon.EnderDragon"
    private const val ITEM = "net.minecraft.world.item.Item"
    private val playerRoots = setOf("Player", "ServerPlayer", "AbstractClientPlayer", "LocalPlayer", "RemotePlayer", "FakePlayer")
    private val provedPatternOwners = setOf(SERVER_PLAYER, LIVING_ENTITY, CAT, PLAYER, DRAGON)

    // Verified native world accessors. ServerPlayer's old getter is covariant;
    // use the inherited Entity descriptor to keep the 1.20.1 Level expression type.
    private val owners = setOf(
        ENTITY, SERVER_PLAYER, DRAGON,
        "net.minecraft.world.entity.LivingEntity",
        PLAYER,
        "net.minecraft.world.entity.TamableAnimal",
        "net.minecraft.world.entity.animal.Cat",
        "net.minecraft.world.entity.projectile.FishingHook",
        "net.minecraft.world.entity.projectile.ThrowableItemProjectile",
        "net.minecraft.client.player.AbstractClientPlayer",
    )

    // A lexical superclass is not a receiver. The direct native Item
    // hierarchy has no member type masking these SDK names on either side.
    private val lexicalParents = owners + ITEM

    // LiquidBlock is a lexical scope, not an Entity receiver. On the pinned
    // native APIs its block and bucket-pickup hierarchies do not supply a
    // nested Player. Include both sides of that proof in the source census.
    private const val LIQUID = "net.minecraft.world.level.block.LiquidBlock"
    private val liquidHierarchy = setOf(
        LIQUID,
        "net.minecraft.world.level.block.Block",
        "net.minecraft.world.level.block.state.BlockBehaviour",
        "net.minecraft.world.level.block.BucketPickup",
        "net.minecraft.world.level.ItemLike",
        "net.minecraft.world.flag.FeatureElement",
        "net.minecraftforge.common.extensions.IForgeBlock",
        "net.minecraftforge.common.extensions.IForgeBucketPickup",
    )

    private const val LIVING_TICK = "net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent"
    private const val USE_ITEM_FINISH = "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish"
    private const val PLAYER_TICK = "net.minecraftforge.event.TickEvent.PlayerTickEvent"
    private val eventTypes = setOf(LIVING_TICK, USE_ITEM_FINISH, PLAYER_TICK)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun isWithin(node: Node, scope: Node): Boolean {
        var parent: Node? = node
        while (parent != null) {
            if (parent === scope) return true
            parent = parent.parentNode.orElse(null)
        }
        return false
    }

    private fun anonymousBoundary(node: Node): Boolean =
        node is EnumConstantDeclaration || node is ObjectCreationExpr && node.anonymousClassBody.isPresent

    private fun lexicalCallable(call: Node): CallableDeclaration<*>? {
        var node = call.parentNode.orElse(null)
        while (node != null && node !is CallableDeclaration<*>) {
            if (node is TypeDeclaration<*> || anonymousBoundary(node)) return null
            node = node.parentNode.orElse(null)
        }
        return node as? CallableDeclaration<*>
    }

    private fun lexicalType(name: String, call: Node): Type? {
        val method = lexicalCallable(call) ?: return null
        // Owner and lexical scope are not guessed. Narrow ServerPlayer flow is proved separately.
        if (method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
        if (parameters.size + locals.size != 1) return null
        parameters.singleOrNull()?.let { parameter ->
            if (parameter.isVarArgs) return null
            val owner = parameter.parentNode.orElse(null)
            return when {
                owner === method -> parameter.type
                owner is LambdaExpr && isWithin(call, owner.body) -> parameter.type
                owner is CatchClause && isWithin(call, owner.body) -> parameter.type
                else -> null
            }
        }
        val local = locals.single()
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val owner = declaration.parentNode.orElse(null)
        if (owner is ForEachStmt) return local.type.takeIf { isWithin(call, owner.body) }
        val stmt = owner as? ExpressionStmt ?: return null
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return null
        val uses = block.statements.firstOrNull { isWithin(call, it) } ?: return null
        val declarationIndex = block.statements.indexOfFirst { it === stmt }
        val useIndex = block.statements.indexOfFirst { it === uses }
        return local.type.takeIf { declarationIndex in 0 until useIndex }
    }

    private fun unwrap(expression: Expression): Expression {
        var result = expression
        while (result is EnclosedExpr) result = result.inner
        return result
    }

    private fun binding(expression: Expression): TypePatternExpr? =
        (unwrap(expression) as? InstanceOfExpr)?.pattern?.orElse(null) as? TypePatternExpr

    // All operands of a true AND or a false OR were evaluated with that truth
    // value. A negated instanceof contributes a binding only on its false path.
    private fun conditionBinds(expression: Expression, truth: Boolean, pattern: TypePatternExpr): Boolean {
        val condition = unwrap(expression)
        if (condition is UnaryExpr && condition.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            return conditionBinds(condition.expression, !truth, pattern)
        }
        if (condition is BinaryExpr && ((truth && condition.operator == BinaryExpr.Operator.AND) ||
                (!truth && condition.operator == BinaryExpr.Operator.OR))) {
            return conditionBinds(condition.left, truth, pattern) || conditionBinds(condition.right, truth, pattern)
        }
        return truth && binding(condition) === pattern
    }

    private fun exitsWithReturn(statement: Statement): Boolean =
        statement is ReturnStmt || (statement is BlockStmt && statement.statements.singleOrNull() is ReturnStmt)

    private fun provesAfterGuard(statement: Statement, pattern: TypePatternExpr): Boolean {
        val guard = statement as? IfStmt ?: return false
        return !guard.elseStmt.isPresent && exitsWithReturn(guard.thenStmt) &&
            conditionBinds(guard.condition, false, pattern)
    }

    private fun precedesInBlock(statement: Statement, call: MethodCallExpr): Boolean {
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        val use = block.statements.indexOfFirst { isWithin(call, it) }
        return block.statements.indexOfFirst { it === statement } in 0 until use
    }

    private fun localStatement(variable: VariableDeclarator): ExpressionStmt? {
        val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        return statement.takeIf { it.parentNode.orElse(null) is BlockStmt }
    }

    private fun flowPatternDominates(pattern: TypePatternExpr, call: MethodCallExpr, method: CallableDeclaration<*>): Boolean {
        var parent = call.parentNode.orElse(null)
        while (parent != null && parent !== method) {
            if (parent is IfStmt && isWithin(call, parent.thenStmt) && conditionBinds(parent.condition, true, pattern)) return true
            if (parent is BinaryExpr && isWithin(call, parent.right)) {
                val truth = when (parent.operator) {
                    BinaryExpr.Operator.AND -> true
                    BinaryExpr.Operator.OR -> false
                    else -> null
                }
                if (truth != null && conditionBinds(parent.left, truth, pattern)) return true
            }
            if (parent is BlockStmt && parent.statements.any {
                provesAfterGuard(it, pattern) && precedesInBlock(it, call)
            }) return true
            parent = parent.parentNode.orElse(null)
        }
        return false
    }

    private data class Binding(val type: Type, val pattern: Boolean)

    // These verified lexical flows do not resolve external receiver expressions.
    private fun flowingType(receiver: Expression, call: MethodCallExpr): Binding? {
        val name = (unwrap(receiver) as? NameExpr)?.nameAsString ?: return null
        val method = lexicalCallable(call) ?: return null
        if (method.findAll(Parameter::class.java).any { it.nameAsString == name }) return null
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
        val patterns = method.findAll(TypePatternExpr::class.java).filter { it.nameAsString == name }
        if (patterns.isNotEmpty()) {
            if (locals.isNotEmpty()) return null
            return patterns.singleOrNull()?.takeIf { flowPatternDominates(it, call, method) }
                ?.let { Binding(it.type, true) }
        }
        val direct = locals.map { it to (localStatement(it) ?: return null) }
        return direct.singleOrNull { (_, stmt) -> precedesInBlock(stmt, call) }?.first?.let { Binding(it.type, false) }
    }

    // Java 17 makes the pattern visible in a short-circuited condition
    // and, for a negative guard with an early return, after the guard.
    // A Player is not an eligible witness: the 1.19.2 ServerPlayer bridge
    // dispatches to a covariant getter with an extra checkcast.
    private fun guardedLivingRead(call: MethodCallExpr, host: ClassOrInterfaceDeclaration): Boolean {
        if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
            call.findAncestor(LambdaExpr::class.java).isPresent) return false
        val receiver = unwrap(call.scope.orElse(null) ?: return false) as? NameExpr ?: return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        if (method.parentNode.orElse(null) !== host || !method.isStatic || method.typeParameters.isNotEmpty()) return false
        val flow = flowingType(receiver, call) ?: return false
        if (!flow.pattern || flow.type.asString() != "LivingEntity") return false
        val variable = receiver.nameAsString
        if (method.findAll(AssignExpr::class.java).any {
                (unwrap(it.target) as? NameExpr)?.nameAsString == variable
            }) return false

        // Match the same binding twice, not merely two equal spellings
        // somewhere in a boolean expression. Keep the two tests adjacent.
        fun prefix(expression: BinaryExpr): Boolean {
            val negative = expression.operator == BinaryExpr.Operator.OR
            if (!negative && expression.operator != BinaryExpr.Operator.AND) return false
            fun tested(part: Expression, inverted: Boolean): Expression? {
                val node = unwrap(part)
                if (!inverted) return node
                if (node !is UnaryExpr || node.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return null
                return unwrap(node.expression)
            }
            val pattern = binding(tested(expression.left, negative) ?: return false)
            if (pattern?.type !== flow.type) return false
            val exclude = tested(expression.right, !negative) as? InstanceOfExpr ?: return false
            return !exclude.pattern.isPresent && exclude.type.asString() == "Player" &&
                (unwrap(exclude.expression) as? NameExpr)?.nameAsString == variable
        }
        fun startsWithTests(expression: Expression, operator: BinaryExpr.Operator): Boolean {
            var top = unwrap(expression)
            while (top is BinaryExpr && top.operator == operator) {
                if (prefix(top)) return true
                top = unwrap(top.left)
            }
            return false
        }

        var current = call.parentNode.orElse(null)
        while (current != null && current !== method) {
            when (current) {
                is BinaryExpr -> if (isWithin(call, current.right) &&
                    startsWithTests(current.left, current.operator)) return true
                is IfStmt -> if (isWithin(call, current.thenStmt) &&
                    startsWithTests(current.condition, BinaryExpr.Operator.AND)) return true
                is BlockStmt -> if (current.statements.any { guard ->
                        guard is IfStmt && precedesInBlock(guard, call) && guard.elseStmt.isEmpty &&
                            exitsWithReturn(guard.thenStmt) && startsWithTests(guard.condition, BinaryExpr.Operator.OR)
                    }) return true
            }
            current = current.parentNode.orElse(null)
        }
        return false
    }

    // These SDK packages and java.base contribute exactly one LivingEntity.
    // Reject a replacement in any source set or package prefix before using
    // that fact. Other wildcard owners are not evidence of SDK identity.
    private val livingPackage = LIVING_ENTITY.substringBeforeLast('.')
    private val livingImports = setOf(livingPackage, "$livingPackage.ai.attributes", "java.util")

    private fun guardedLivingScopes(
        root: Path, unit: CompilationUnit, shadows: Set<String>, calls: List<MethodCallExpr>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || "LivingEntity" in shadows || "Player" in shadows ||
            !singleType(unit, PLAYER) || unit.imports.any {
                it.isStatic || !it.isAsterisk && it.name.identifier == "LivingEntity"
            })
            return null
        val stars = unit.imports.filter { it.isAsterisk }.map { it.nameAsString }.toSet()
        if (livingPackage !in stars || !livingImports.containsAll(stars)) return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val reads = calls.filter { it.nameAsString == "level" }
        if (reads.isEmpty() || reads.any { !guardedLivingRead(it, host) } ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in worldSlots }) return null
        val scopes = (stars + pkg + "java.lang").mapTo(linkedSetOf()) { "$it.LivingEntity" } + PLAYER
        if (Forge1192NativeOwnerCensus.conflict(root, scopes) != null) return null
        return scopes
    }

    private const val INFERRED_READ =
        "An inferred Entity world read needs a direct, player-excluding guard outside mixins"
    private const val INFERRED_REFERENCE =
        "An inferred Entity method reference cannot prove the world accessor dispatch"

    // An explicit cast gives a var local its exact compile-time type. Do
    // not extend that to a method result, a field, a conditional or an
    // arbitrary expression on the right-hand side of the declaration.
    private fun castAlias(
        site: Node, receiver: Expression, unit: CompilationUnit, shadows: Set<String>,
    ): String? {
        // JavaParser can attach a functional-interface cast to the
        // scope of "(Fn) (alias)::level". In contrast the scope of
        // "((Other) (alias))::level" is itself enclosed: that cast
        // really changes the receiver type and must stay opaque.
        val value = if (site is MethodReferenceExpr && receiver is CastExpr &&
            receiver.expression is EnclosedExpr) receiver.expression else receiver
        val name = when (val scope = unwrap(value)) {
            is NameExpr -> scope.nameAsString
            // JavaParser also uses TypeExpr for a simple bound reference.
            is TypeExpr -> (scope.type as? ClassOrInterfaceType)?.takeIf {
                site is MethodReferenceExpr && it.scope.isEmpty && it.typeArguments.isEmpty && it.annotations.isEmpty()
            }?.nameAsString
            else -> null
        } ?: return null
        val binding = lexicalType(name, site)?.takeIf { it.isVarType } ?: return null
        val local = binding.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val cast = unwrap(local.initializer.orElse(null) ?: return null) as? CastExpr ?: return null
        return nativeOwner(cast.type, unit, shadows, setOf(ENTITY, LIVING_ENTITY))
    }

    // An Entity can be a ServerPlayer. Its old getter has an extra bridge
    // and a narrowing cast. Require the *same local* to exclude every
    // Player on this path. Keep all calls virtual, replacing only the
    // member token. An earlier check of a same-named field is no proof.
    private fun guardedAlias(
        call: MethodCallExpr, unit: CompilationUnit, shadows: Set<String>,
    ): Boolean {
        if ("Player" in shadows || !singleType(unit, PLAYER) ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            call.findAncestor(LambdaExpr::class.java).isPresent) return false
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1) return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        if (method.parentNode.orElse(null) !== host || !method.isStatic || method.typeParameters.isNotEmpty()) return false
        val name = (unwrap(call.scope.orElse(null) ?: return false) as? NameExpr)?.nameAsString ?: return false
        val local = lexicalType(name, call)?.parentNode?.orElse(null) as? VariableDeclarator ?: return false
        val declaration = localStatement(local) ?: return false
        val body = method.body.orElse(null) ?: return false
        if (declaration.parentNode.orElse(null) !== body ||
            method.findAll(AssignExpr::class.java).any {
                (unwrap(it.target) as? NameExpr)?.nameAsString == name
            }) return false

        val index = body.statements.indexOfFirst { it === declaration }
        if (index < 0) return false
        for (i in index + 1 until body.statements.size) {
            val guard = body.statements[i] as? IfStmt ?: continue
            if (guard.elseStmt.isPresent) continue
            val condition = unwrap(guard.condition)
            val inverted = condition is UnaryExpr && condition.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT
            val test = if (inverted) unwrap((condition as UnaryExpr).expression) else condition
            if (test !is InstanceOfExpr || test.pattern.isPresent || test.type.asString() != "Player" ||
                (unwrap(test.expression) as? NameExpr)?.nameAsString != name) continue
            if (inverted && isWithin(call, guard.thenStmt)) return true
            if (!inverted && exitsWithReturn(guard.thenStmt) && precedesInBlock(guard, call)) return true
        }
        return false
    }

    private fun nativePackageRootIsClear(unit: CompilationUnit, shadows: Set<String>): Boolean =
        "net" !in shadows && unit.imports.none {
            it.isAsterisk || it.nameAsString.substringAfterLast('.') == "net"
        }

    private fun nativeOwner(
        type: Type?, unit: CompilationUnit, shadows: Set<String>, allowed: Set<String> = owners,
    ): String? {
        val ref = type as? ClassOrInterfaceType ?: return null
        var segment: ClassOrInterfaceType? = ref
        while (segment != null) {
            if (segment.typeArguments.isPresent) return null
            segment = segment.scope.orElse(null)
        }
        val name = ref.nameWithScope
        if (name in allowed) return name.takeIf { nativePackageRootIsClear(unit, shadows) }
        if ('.' in name || name in shadows) return null
        val imported = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == name
        } ?: return null
        return imported.nameAsString.takeIf { it in allowed }
    }

    // A nested type inherited from an authored superclass or interface
    // outranks an explicit import. A qualified package can be masked too.
    // Keep only plain lexical scopes or an inspected direct native parent.
    private fun clearAncestors(call: MethodCallExpr, unit: CompilationUnit, shadows: Set<String>): Boolean {
        var at: Node? = call
        while (at != null) {
            when (at) {
                is ClassOrInterfaceDeclaration -> {
                    if (at.implementedTypes.isNotEmpty()) return false
                    if (at.extendedTypes.isNotEmpty() &&
                        nativeOwner(at.extendedTypes.singleOrNull(), unit, shadows, lexicalParents) == null) return false
                }
                // A record has the fixed JDK Record superclass. Only an explicit
                // method's lexical bindings qualify, never a component, implicit
                // accessor, compact constructor or an inherited member type.
                is RecordDeclaration -> if (at.implementedTypes.isNotEmpty() ||
                    lexicalCallable(call) !is MethodDeclaration) return false
                is TypeDeclaration<*> -> return false
                else -> if (anonymousBoundary(at)) return false
            }
            at = at.parentNode.orElse(null)
        }
        return true
    }

    // Do not widen lexicalParents: a verified Player parameter says nothing
    // about this, a field, another native class, an event or a cast.
    private fun directLiquidPlayer(
        receiver: Expression, call: MethodCallExpr, unit: CompilationUnit, shadows: Set<String>,
    ): Boolean {
        val name = (receiver as? NameExpr)?.nameAsString ?: return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.parentNode.orElse(null) !== unit || type.isInterface || type.implementedTypes.isNotEmpty()) return false
        val parent = type.extendedTypes.singleOrNull() ?: return false
        if (parent.scope.isPresent || parent.nameAsString != "LiquidBlock" ||
            !nativePackageRootIsClear(unit, shadows) || unit.imports.any { it.isStatic } ||
            nativeOwner(parent, unit, shadows, setOf(LIQUID)) != LIQUID) return false
        return directPlayerParameter(name, call, method, unit, shadows)
    }

    private const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
    private const val SLOT = "net.minecraft.world.inventory.Slot"
    private const val CONTAINER = "net.minecraft.world.Container"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private val menuOwners = setOf(MENU, SLOT, CONTAINER, ITEM_STACK,
        "net.minecraftforge.common.extensions.IForgeEntity",
        "net.minecraftforge.common.extensions.IForgeLivingEntity",
        "net.minecraftforge.common.extensions.IForgePlayer", "java.lang.Override")

    private val menuShortNames = setOf("Player", "AbstractContainerMenu", "Slot", "Override", "ItemStack", "Container")
    private val menuPackages = setOf(PLAYER, MENU, CONTAINER, ITEM_STACK).map { it.substringBeforeLast('.') }.toSet()

    private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
    private const val HANDLER_SLOT = "net.minecraftforge.items.SlotItemHandler"
    private const val NONNULL_PARAMETERS = "javax.annotation.ParametersAreNonnullByDefault"

    // A field expression is not a lexical Player variable. In particular a
    // subtype may hide Inventory.player, even if it inherits the other slots.
    // Only a parameter declared as the native Inventory selects this field.
    private fun inventoryPlayerRead(field: FieldAccessExpr, method: MethodDeclaration, call: MethodCallExpr): Boolean {
        val variable = field.scope as? NameExpr ?: return false
        if (!method.isPrivate || !method.isStatic || method.annotations.isNotEmpty() ||
            field.nameAsString != "player") return false
        val parameter = method.parameters.singleOrNull { it.nameAsString == variable.nameAsString } ?: return false
        return parameter.isFinal && !parameter.isVarArgs && parameter.annotations.isEmpty() &&
            parameter.type.asString() == "Inventory" && lexicalType(variable.nameAsString, call) === parameter.type
    }

    // Here the only lookup is this.<field>. Neither an inherited field nor
    // a field on an arbitrary slot expression is a binding witness.
    private fun slotPlayerRead(
        field: FieldAccessExpr, method: MethodDeclaration, host: ClassOrInterfaceDeclaration,
    ): Boolean {
        val self = field.scope as? ThisExpr ?: return false
        val marker = method.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return false
        if (self.typeName.isPresent || method.isStatic || !method.isProtected ||
            marker.nameAsString != "Override" ||
            method.nameAsString != "checkTakeAchievements" || !method.type.isVoidType) return false
        val argument = method.parameters.singleOrNull() ?: return false
        if (argument.isVarArgs || argument.annotations.isNotEmpty() || argument.type.asString() != "ItemStack") return false
        val member = host.fields.singleOrNull { d -> d.variables.any { it.nameAsString == field.nameAsString } }
            ?: return false
        return member.isPrivate && member.isFinal && !member.isStatic && member.annotations.isEmpty() &&
            member.variables.singleOrNull()?.type?.asString() == "Player"
    }

    private fun memberPlayerScopes(
        unit: CompilationUnit, shadows: Set<String>, calls: List<MethodCallExpr>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val parent = host.extendedTypes.singleOrNull()?.asString() ?: return null
        if (unit.packageDeclaration.isEmpty || host.isInterface || !host.isPublic || host.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "Override" } ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in worldSlots } ||
            calls.any { it.nameAsString == "m_9236_" }) return null
        val proof = when (parent) {
            "AbstractContainerMenu" -> setOf(MENU, INVENTORY)
            "SlotItemHandler", "Slot" -> setOf(if (parent == "Slot") SLOT else HANDLER_SLOT, PLAYER, ITEM_STACK)
            else -> return null
        }
        if (proof.any { it.substringAfterLast('.') in shadows || !singleType(unit, it) }) return null
        val census = proof.toMutableSet()
        if (host.annotations.isNotEmpty()) {
            val tag = host.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
            if (tag.nameAsString != "ParametersAreNonnullByDefault" ||
                !singleType(unit, NONNULL_PARAMETERS)) return null
            census += NONNULL_PARAMETERS
        }
        val reads = calls.filter { it.nameAsString == "level" }
        if (reads.isEmpty()) return null
        for (call in reads) {
            if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                call.findAncestor(LambdaExpr::class.java).isPresent) return null
            val field = call.scope.orElse(null) as? FieldAccessExpr ?: return null
            val method = lexicalCallable(call) as? MethodDeclaration ?: return null
            if (field.typeArguments.isPresent || method.parentNode.orElse(null) !== host ||
                method.receiverParameter.isPresent) return null
            if (parent == "AbstractContainerMenu") {
                if (!inventoryPlayerRead(field, method, call)) return null
            } else if (!slotPlayerRead(field, method, host)) return null
        }
        // Direct menu and slot bases have no inherited type hiding these
        // names. Keep the existing full source census and Player dispatch
        // checks, including auxiliary source sets, before publishing any edit.
        return census
    }

    private fun menuType(unit: CompilationUnit, qualified: String, demand: Boolean): Boolean {
        if (singleType(unit, qualified)) return true
        if (!demand) return false
        val short = qualified.substringAfterLast('.')
        return unit.imports.none { !it.isAsterisk && it.name.identifier == short } &&
            unit.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == qualified.substringBeforeLast('.') }
    }

    // Player is the only source and target declaration of that name in
    // these SDK packages. An on-demand import has lower priority than
    // members, single imports and same-package types. Do not infer a type
    // merely from a wildcard, or from absence in a partial class path.
    private fun menuDemand(
        unit: CompilationUnit, graph: Map<Path, String>, main: Path, parser: JavaParser,
    ): Set<String>? {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (unit.imports.any { it.isStatic || !it.isAsterisk && it.name.identifier == "Player" }) return null
        val stars = unit.imports.filter { it.isAsterisk }.map { it.nameAsString }.toSet()
        if (PLAYER.substringBeforeLast('.') !in stars || !menuType(unit, MENU, true)) return null
        return menuWitness(graph, main, parser, pkg, stars, menuShortNames)
    }

    private fun menuWitness(
        graph: Map<Path, String>, main: Path, parser: JavaParser,
        pkg: String, stars: Set<String>, shortNames: Set<String>,
    ): Set<String>? {
        // Each additional package must have a concrete production witness.
        // All graph roots, including tests, provide negative evidence.
        val missing = (stars - menuPackages).toMutableSet()
        val visible = stars + pkg + "java.lang"
        for ((file, text) in graph) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return null
            val peer = parsed.result.get()
            val owner = peer.packageDeclaration.orElse(null)?.nameAsString ?: return null
            if (owner !in visible) continue
            if (peer.types.any { it.nameAsString in shortNames }) return null
            if (main.resolve(owner.replace('.', '/')) == file.parent && peer.types.isNotEmpty()) missing.remove(owner)
        }
        if (missing.isNotEmpty()) return null
        // Census also rejects a type masking any prefix of these packages.
        val scopes = linkedSetOf<String>()
        for (owner in visible) for (name in shortNames) scopes += "$owner.$name"
        return scopes
    }

    // Neither native lexical parent supplies a nested Player. Check the
    // imported declarations, not the spelling of the class or the variable.
    private fun menuHost(unit: CompilationUnit, shadows: Set<String>, demand: Boolean): ClassOrInterfaceDeclaration? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!host.isPublic || host.isInterface || host.annotations.isNotEmpty() ||
            host.implementedTypes.isNotEmpty() || host.extendedTypes.singleOrNull()?.asString() != "AbstractContainerMenu" ||
            unit.packageDeclaration.isEmpty || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() || hasMixin(unit) ||
            unit.imports.any { it.isAsterisk && !demand || it.isStatic || it.name.identifier == "Override" } ||
            shadows.any { it in menuShortNames } ||
            !menuType(unit, MENU, demand) || !menuType(unit, PLAYER, demand)) return null
        return host
    }

    // A project superclass can hide a single-type import with an inherited
    // member class. Resolve one production edge only, down to Object. This
    // proves lexical binding, not runtime dispatch: the graph checks below
    // must still cover the selected receiver and all of its possible peers.
    private val argumentOwners = setOf(PLAYER, SERVER_PLAYER, LIVING_ENTITY)
    private val implicitNames = setOf("Player", "ServerPlayer", "LivingEntity", "Entity", "net")
    private val packageWord = Regex("[A-Za-z_][A-Za-z0-9_]*")

    private fun namedClass(unit: CompilationUnit): ClassOrInterfaceDeclaration? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!type.isPublic || type.isInterface || type.typeParameters.isNotEmpty() ||
            type.implementedTypes.isNotEmpty() || type.annotations.isNotEmpty() ||
            unit.packageDeclaration.isEmpty || hasMixin(unit)) return null
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in implicitNames } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in implicitNames }) return null
        return type
    }

    private fun parameterOwner(
        call: MethodCallExpr, host: Node, unit: CompilationUnit, shadows: Set<String>,
    ): String? {
        val method = lexicalCallable(call) as? MethodDeclaration ?: return null
        val receiver = call.scope.orElse(null) as? NameExpr ?: return null
        if (method.parentNode.orElse(null) !== host || method.isStatic || method.body.isEmpty ||
            method.receiverParameter.isPresent || method.typeParameters.isNotEmpty() ||
            call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
            call.findAncestor(LambdaExpr::class.java).isPresent) return null
        val name = receiver.nameAsString
        val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: return null
        val type = parameter.type as? ClassOrInterfaceType ?: return null
        if (parameter.isVarArgs || parameter.annotations.isNotEmpty() || type.annotations.isNotEmpty() ||
            type.scope.isPresent || lexicalType(name, call) !== type) return null
        val owner = nativeOwner(type, unit, shadows, argumentOwners) ?: return null
        return owner.takeIf { singleType(unit, it) && (it != SERVER_PLAYER || nativePackageRootIsClear(unit, shadows)) }
    }

    private data class ArgumentScope(
        val parentPackage: String,
        val owners: Map<MethodCallExpr, String>,
        val nativeParents: Set<String> = emptySet(),
        val outside: Node? = null,
        val reason: String? = null,
    )

    private const val MOB_EFFECT = "net.minecraft.world.effect.MobEffect"
    private const val EFFECT_EXTENSION = "net.minecraftforge.common.extensions.IForgeMobEffect"

    // This one native edge has its own inherited type surface, including
    // Forge's extension. Do not treat it as an arbitrary inspected source
    // parent or as a license to rewrite other callbacks on the same class.
    private fun effectTick(
        host: ClassOrInterfaceDeclaration, unit: CompilationUnit, local: String, shadows: Set<String>,
        reads: List<MethodCallExpr>, owners: Map<MethodCallExpr, String>,
    ): ArgumentScope? {
        if ("Override" in shadows || unit.imports.any {
                it.isAsterisk || it.name.identifier == "Override" && it.nameAsString != "java.lang.Override"
            }) return null
        val tick = host.methods.singleOrNull { it.nameAsString == "applyEffectTick" } ?: return null
        val annotation = tick.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
        if (annotation.nameAsString != "Override" || !tick.isPublic || !tick.type.isVoidType ||
            tick.type.annotations.isNotEmpty() || tick.parameters.size != 2) return null
        val subject = tick.parameters[0]
        val amplifier = tick.parameters[1]
        if (amplifier.isVarArgs || amplifier.annotations.isNotEmpty() ||
            amplifier.type.annotations.isNotEmpty() || amplifier.type.asString() != "int") return null
        // parameterOwner has independently required a unique direct parameter
        // binding and an explicit single-type import for each read.
        if (reads.any { read ->
                lexicalCallable(read) !== tick || owners[read] != LIVING_ENTITY ||
                    (read.scope.orElse(null) as? NameExpr)?.nameAsString != subject.nameAsString
            }) return null
        return ArgumentScope(MOB_EFFECT.substringBeforeLast('.'), owners,
            setOf(MOB_EFFECT, EFFECT_EXTENSION, "java.lang.Override", "$local.Override"))
    }

    private const val ITEMS = "net.minecraft.world.item"
    private val toolBases = setOf("TieredItem", "DiggerItem", "PickaxeItem")
    private val toolAncestors = toolBases.mapTo(linkedSetOf()) { "$ITEMS.$it" } + setOf(
        ITEM, ITEM_STACK, "$ITEMS.Vanishable", "net.minecraft.world.level.ItemLike",
        "net.minecraft.world.flag.FeatureElement", "net.minecraftforge.common.extensions.IForgeItem",
        "java.lang.Override",
    )

    // In these Forge callbacks the receiver must be the Player parameter
    // itself. A verified tool superclass proves no other player-valued read.
    private fun toolPlayer(
        host: ClassOrInterfaceDeclaration, unit: CompilationUnit, local: String, shadows: Set<String>,
        parentName: String, reads: List<MethodCallExpr>, owners: Map<MethodCallExpr, String>,
    ): ArgumentScope? {
        val onDemand = unit.imports.filter { it.isAsterisk }
        if (onDemand.size > 1 || onDemand.any { it.nameAsString != ITEMS } ||
            unit.imports.any { !it.isAsterisk && it.name.identifier == "Override" &&
                it.nameAsString != "java.lang.Override" } ||
            shadows.any { it in setOf("Override", "ItemStack", "BlockPos") }) return null
        val reserved = toolAncestors.toMutableSet()
        reserved += BLOCK_POS
        reserved += "$local.Override"
        if (onDemand.isNotEmpty()) reserved += "$ITEMS.Override"
        for (type in listOf(parentName, "ItemStack")) {
            if (singleType(unit, "$ITEMS.$type")) continue
            if (onDemand.isEmpty() || unit.imports.any { !it.isAsterisk && it.name.identifier == type }) return null
            // An on-demand import does not override a type from this package.
            reserved += "$local.$type"
            reserved += "java.lang.$type"
        }
        for (read in reads) {
            val method = lexicalCallable(read) as? MethodDeclaration ?: return null
            val annotation = method.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
            if (annotation.nameAsString != "Override" || !method.isPublic ||
                method.type.asString() != "boolean" || method.type.annotations.isNotEmpty() ||
                host.methods.count { it.nameAsString == method.nameAsString } != 1 ||
                method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() ||
                    it.type.annotations.isNotEmpty() }) return null
            val expected = when (method.nameAsString) {
                "onBlockStartBreak" -> listOf(ITEM_STACK, BLOCK_POS, PLAYER)
                "onLeftClickEntity" -> listOf(ITEM_STACK, PLAYER, ENTITY)
                else -> return null
            }
            if (method.parameters.map { it.type.asString() } != expected.map { it.substringAfterLast('.') } ||
                expected.drop(1).any { !singleType(unit, it) }) return null
            val player = method.parameters[expected.indexOf(PLAYER)]
            if (owners[read] != PLAYER ||
                (read.scope.orElse(null) as? NameExpr)?.nameAsString != player.nameAsString) return null
        }
        return ArgumentScope(ITEMS, owners, reserved)
    }

    private val enumAncestry = setOf(
        "java.lang.Enum", "java.lang.Comparable", "java.lang.constant.Constable", "java.io.Serializable",
    )

    // Enum constants can own class bodies and an implemented interface
    // can supply inherited member types. Only direct instance methods of
    // a plain enum have the JDK-only ancestry checked here.
    private fun plainEnum(
        host: EnumDeclaration, unit: CompilationUnit, path: Path, main: Path, shadows: Set<String>,
    ): Boolean {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        if (!host.isPublic || host.implementedTypes.isNotEmpty() || host.annotations.isNotEmpty() ||
            host.entries.isEmpty() || main.resolve(pkg.replace('.', '/')).resolve(host.nameAsString + ".java") != path ||
            unit.imports.any { it.isStatic || it.isAsterisk } || shadows.any { it in implicitNames }) return false
        return host.entries.none { entry ->
            entry.classBody.isNotEmpty() || entry.nameAsString in implicitNames ||
                entry.tokenRange.orElse(null)?.any { it.text == "{" } != false
        }
    }

    private fun blockArgumentHost(
        unit: CompilationUnit, path: Path, main: Path, shadows: Set<String>,
    ): ClassOrInterfaceDeclaration? {
        if (!singleType(unit, BLOCK_ENTITY)) return null
        val host = namedClass(unit) ?: return null
        val parent = host.extendedTypes.singleOrNull() ?: return null
        if (parent.nameAsString != "BlockEntity" || parent.scope.isPresent ||
            parent.typeArguments.isPresent || parent.annotations.isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            shadows.any { it in implicitNames || it == "BlockEntity" }) return null
        val pkg = unit.packageDeclaration.get().nameAsString
        return host.takeIf { main.resolve(pkg.replace('.', '/')).resolve(host.nameAsString + ".java") == path }
    }

    // A field name is not a method parameter, and a bound reference can
    // escape. Surface either before publishing a partial plan for this host.
    private fun unprovedParameterRead(
        host: Node, unit: CompilationUnit, shadows: Set<String>, calls: List<MethodCallExpr>,
        includeLocalReferences: Boolean = false, constructor: ConstructorDeclaration? = null,
    ): Node? {
        fun witness(site: Node, receiver: Expression): Boolean {
            val method = lexicalCallable(site) ?: return false
            if (constructor == null && method !is MethodDeclaration || constructor != null && method !== constructor) return false
            if (method.parentNode.orElse(null) !== host || method.typeParameters.isNotEmpty()) return false
            // In (Supplier<...>) this.field::level the cast targets the
            // method reference, even when JavaParser places it on the scope.
            // A cast of the receiver itself, ((View) this.field)::level,
            // is parenthesized; do not infer its type from the operand.
            val expr = if (site is MethodReferenceExpr && receiver is CastExpr)
                unwrap(receiver.expression) else unwrap(receiver)
            val name = when (expr) {
                is NameExpr -> expr.nameAsString
                is FieldAccessExpr -> expr.nameAsString.takeIf {
                    (expr.scope as? ThisExpr)?.typeName?.isEmpty == true
                }
                // A simple bound reference can also parse as a TypeExpr.
                is TypeExpr -> (expr.type as? ClassOrInterfaceType)?.takeIf {
                    site is MethodReferenceExpr && it.scope.isEmpty && it.typeArguments.isEmpty && it.annotations.isEmpty()
                }?.nameAsString
                else -> null
            } ?: return false
            val local = if (expr is FieldAccessExpr) null else lexicalType(name, site)
            val type = if (local != null) {
                if (site !is MethodReferenceExpr || !includeLocalReferences &&
                    method.parameters.none { it.type === local }) return false
                local
            } else {
                if (expr !is FieldAccessExpr && (method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
                        method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
                        method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name })) return false
                val fields = when (host) {
                    is TypeDeclaration<*> -> host.fields
                    is ObjectCreationExpr -> host.anonymousClassBody.orElse(null)
                        ?.filterIsInstance<FieldDeclaration>() ?: return false
                    else -> return false
                }
                fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }?.type ?: return false
            }
            val owner = nativeOwner(type, unit, shadows) ?: return false
            return owner == LIVING_ENTITY || owner == PLAYER
        }
        return unit.findAll(MethodReferenceExpr::class.java).firstOrNull {
            it.identifier == "level" && witness(it, it.scope)
        } ?: calls.firstOrNull {
            it.nameAsString == "level" && it.arguments.isEmpty() && it.typeArguments.isEmpty &&
                it.scope.isPresent && witness(it, it.scope.get())
        }
    }

    private fun enumParameters(
        host: EnumDeclaration, unit: CompilationUnit, path: Path, main: Path, shadows: Set<String>,
        calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        if (!plainEnum(host, unit, path, main, shadows) ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }) return null
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (read in calls) {
            if (read.nameAsString != "level") continue
            val method = lexicalCallable(read) as? MethodDeclaration ?: return null
            if (!method.isPublic) return null
            val owner = parameterOwner(read, host, unit, shadows) ?: return null
            if (owner != LIVING_ENTITY && owner != PLAYER) return null
            owners[read] = owner
        }
        return if (owners.isEmpty()) null else ArgumentScope("java.lang", owners, enumAncestry)
    }

    // A callback parameter in an anonymous class is declared by that
    // class, not by the enclosing registry. Resolve one authored base and
    // check BOTH lexical scopes before trusting the explicit entity import.
    private fun anonymousArgument(
        unit: CompilationUnit, host: ClassOrInterfaceDeclaration,
        path: Path, main: Path, graph: Map<Path, String>, parser: JavaParser,
        shadows: Set<String>, calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        val receiverCalls = calls.filter { it.nameAsString == "level" }
        if ("Override" in shadows || unit.findAll(TypeDeclaration::class.java).size != 1) return null
        val created = unit.findAll(ObjectCreationExpr::class.java)
            .singleOrNull { it.anonymousClassBody.isPresent } ?: return null
        val baseName = created.type.nameAsString
        if (created.scope.isPresent || created.typeArguments.isPresent || created.type.nameWithScope != baseName ||
            created.type.typeArguments.isPresent || created.type.annotations.isNotEmpty() ||
            !packageWord.matches(baseName) || baseName in shadows || baseName == "Override" ||
            baseName in implicitNames) return null
        val local = unit.packageDeclaration.get().nameAsString
        if (local.split('.').any { !packageWord.matches(it) } ||
            listOf("java", "net.minecraft", "net.minecraftforge").any { local == it || local.startsWith("$it.") })
            return null
        val where = main.resolve(local.replace('.', '/'))
        if (where.resolve(host.nameAsString + ".java") != path || !singleType(unit, LIVING_ENTITY) ||
            unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier in setOf(baseName, "Override") })
            return null

        // A direct field initializer or one enclosing registration call.
        // Neither the wrapper's spelling nor its return type proves a callback.
        val initializer = created.parentNode.orElse(null)
        val value = if (initializer is MethodCallExpr && initializer.scope.isEmpty &&
            initializer.typeArguments.isEmpty && initializer.arguments.singleOrNull() === created) initializer else created
        val variable = value.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (variable.initializer.orElse(null) !== value || variable.type.asString() != baseName ||
            !field.isPublic || !field.isStatic || !field.isFinal || field.annotations.isNotEmpty() ||
            field.variables.size != 1 || field.parentNode.orElse(null) !== host) return null

        val text = graph[where.resolve("$baseName.java")] ?: return null
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return null
        val parsed = parser.parse(text)
        if (!parsed.isSuccessful) return null
        val base = parsed.result.orElse(null) ?: return null
        val parent = namedClass(base) ?: return null
        if (base.packageDeclaration.get().nameAsString != local || parent.nameAsString != baseName ||
            !parent.isAbstract || parent.isFinal || parent.extendedTypes.isNotEmpty() ||
            base.findAll(TypeDeclaration::class.java).size != 1 ||
            base.imports.any { it.isStatic || it.isAsterisk } || !singleType(base, LIVING_ENTITY)) return null

        val unproved = unprovedParameterRead(created, unit, shadows, calls)
        val site = unproved ?: receiverCalls.firstOrNull() ?: return null
        val action = lexicalCallable(site) as? MethodDeclaration ?: return null
        val marker = action.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
        if (marker.nameAsString != "Override" || action.parentNode.orElse(null) !== created ||
            created.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
                .count { it.nameAsString == action.nameAsString } != 1) return null
        val signature = parent.methods.singleOrNull { it.nameAsString == action.nameAsString } ?: return null
        if (!signature.isAbstract || signature.body.isPresent || signature.annotations.isNotEmpty() ||
            signature.parameters.size != action.parameters.size) return null
        for (method in listOf(signature, action)) {
            val params = method.parameters
            if (!method.isPublic || method.isStatic || method.typeParameters.isNotEmpty() ||
                method.receiverParameter.isPresent || params.size !in 1..2 ||
                params.any { it.isVarArgs || it.annotations.isNotEmpty() || it.type.annotations.isNotEmpty() } ||
                params[0].type.asString() != "LivingEntity" ||
                params.size == 2 && params[1].type.asString() != "int") return null
        }
        if (unproved != null) return ArgumentScope(local, emptyMap(), outside = unproved)
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }) return null
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (call in receiverCalls) {
            if (lexicalCallable(call) !== action ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != action.parameters[0].nameAsString ||
                parameterOwner(call, created, unit, shadows) != LIVING_ENTITY) return null
            owners[call] = LIVING_ENTITY
        }
        return ArgumentScope(local, owners, setOf("java.lang.Override", "$local.Override"))
    }

    // Both named SDKs expose this interface directly, with no inherited
    // member types. Only trust an explicitly imported Player local in the
    // exact render slot. Its initializer and every use stay where they were:
    // in particular do not duplicate the singleton lookup or add a null check.
    private const val BLOCK_VIEW = "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
    private const val CLIENT_OWNER = "net.minecraft.client.Minecraft"
    private const val POSE_OWNER = "com.mojang.blaze3d.vertex.PoseStack"
    private const val BUFFER_OWNER = "net.minecraft.client.renderer.MultiBufferSource"
    private val viewOwners = setOf(BLOCK_VIEW, CLIENT_OWNER, POSE_OWNER, BUFFER_OWNER, PLAYER)
    private val viewSlots = viewOwners.mapTo(mutableSetOf("net", "com", "Override")) { it.substringAfterLast('.') }

    private fun viewPlayer(
        unit: CompilationUnit, path: Path, main: Path, shadows: Set<String>, calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        val site = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val api = site.implementedTypes.singleOrNull() ?: return null
        if (api.nameAsString != "BlockEntityRenderer" || api.scope.isPresent || api.annotations.isNotEmpty() ||
            !site.isPublic || site.isInterface || site.extendedTypes.isNotEmpty() || site.typeParameters.isNotEmpty() ||
            site.annotations.isNotEmpty() || unit.imports.any { it.isAsterisk || it.isStatic } ||
            !viewOwners.all { singleType(unit, it) } || shadows.any { it in viewSlots } ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary)) return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (main.resolve(pkg.replace('.', '/')).resolve(site.nameAsString + ".java") != path) return null
        val tile = api.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
        if (tile.scope.isPresent || tile.typeArguments.isPresent || tile.annotations.isNotEmpty()) return null
        val render = site.getMethodsByName("render").singleOrNull() ?: return null
        val signature = listOf(tile.nameAsString, "float", "PoseStack", "MultiBufferSource", "int", "int")
        if (!render.isPublic || render.isStatic || !render.type.isVoidType || render.body.isEmpty ||
            render.receiverParameter.isPresent || render.typeParameters.isNotEmpty() ||
            render.parameters.map { it.type.toString() } != signature ||
            render.parameters.any { it.annotations.isNotEmpty() || it.isVarArgs } ||
            render.annotations.singleOrNull()?.toString() != "@Override" ||
            unit.imports.any { it.name.identifier == "Override" && it.nameAsString != "java.lang.Override" }) return null
        // A field or parameter named Minecraft can silently turn a type
        // qualifier into a value access even with a single-type import.
        if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in viewSlots } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in viewSlots } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in viewSlots }) return null
        val other = unprovedParameterRead(site, unit, shadows, calls, includeLocalReferences = true)
        if (other != null) return ArgumentScope(pkg, emptyMap(), outside = other,
            reason = "A field or bound world reference is not a direct renderer local read")
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }) return null
        val reads = calls.filter { it.nameAsString == "level" }
        if (reads.isEmpty()) return null
        val locals = render.findAll(VariableDeclarator::class.java)
        val value = locals.singleOrNull { it.type.toString() == "Player" } ?: return null
        val statement = localStatement(value) ?: return null
        val declaration = statement.expression as? VariableDeclarationExpr ?: return null
        if (declaration.variables.size != 1 || declaration.annotations.isNotEmpty() ||
            statement.parentNode.orElse(null) !== render.body.get() ||
            site.fields.any { f -> f.variables.any { it.nameAsString == value.nameAsString } } ||
            render.findAll(AssignExpr::class.java).any {
                (unwrap(it.target) as? NameExpr)?.nameAsString == value.nameAsString
            }) return null
        val access = value.initializer.orElse(null) as? FieldAccessExpr ?: return null
        val lookup = access.scope as? MethodCallExpr ?: return null
        if (access.nameAsString != "player" || access.typeArguments.isPresent ||
            lookup.nameAsString != "getInstance" || lookup.typeArguments.isPresent || lookup.arguments.isNotEmpty() ||
            (lookup.scope.orElse(null) as? NameExpr)?.nameAsString != "Minecraft") return null
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (call in reads) {
            val receiver = call.scope.orElse(null) as? NameExpr ?: return null
            if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                receiver.nameAsString != value.nameAsString || lexicalCallable(call) !== render ||
                lexicalType(receiver.nameAsString, call) !== value.type || !precedesInBlock(statement, call) ||
                call.findAncestor(LambdaExpr::class.java).isPresent) return null
            owners[call] = PLAYER
        }
        return ArgumentScope(pkg, owners, viewOwners + setOf(
            BLOCK_ENTITY, "java.lang.Override", "$pkg.Override", "net.minecraft.client.player.LocalPlayer",
            "net.minecraft.client.player.AbstractClientPlayer",
        ))
    }

    // A constructor parameter shadows a same-named menu field. Its
    // receiver never becomes the field merely because the constructor also
    // assigns this.player. Only an immediate access on the actual parameter
    // qualifies; do not move the read into the super call or a field access.
    private const val MENU_TYPE = "net.minecraft.world.inventory.MenuType"

    private fun menuConstructor(
        unit: CompilationUnit, path: Path, main: Path, graph: Map<Path, String>, parser: JavaParser,
        shadows: Set<String>, calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        if (!singleType(unit, MENU) || !singleType(unit, PLAYER) || !singleType(unit, MENU_TYPE)) return null
        val stars = unit.imports.filter { it.isAsterisk }.map { it.nameAsString }.toSet()
        if (stars.size > 1 || stars.any { name ->
                name.split('.').any { !packageWord.matches(it) } ||
                    listOf("java", "javax", "net.minecraft", "net.minecraftforge").any {
                        name == it || name.startsWith("$it.")
                    }
            }) return null
        val host = menuHost(unit, shadows, stars.isNotEmpty()) ?: return null
        val pkg = unit.packageDeclaration.get().nameAsString
        if (main.resolve(pkg.replace('.', '/')).resolve(host.nameAsString + ".java") != path ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary) ||
            "MenuType" in shadows || "net" in shadows) return null
        val constructor = host.constructors.singleOrNull() ?: return null
        val params = constructor.parameters
        if (!constructor.isPublic || constructor.annotations.isNotEmpty() || constructor.receiverParameter.isPresent ||
            constructor.nameAsString != host.nameAsString || params.size < 3 ||
            params.any { it.isVarArgs || it.annotations.isNotEmpty() || it.type.annotations.isNotEmpty() } ||
            params[0].type.toString() != "MenuType<?>" || params[1].type.toString() != "int") return null
        val parent = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        if (parent.isThis || parent.expression.isPresent || parent.typeArguments.isPresent ||
            parent.arguments.size != 2 ||
            parent.arguments.indices.any { i -> (parent.arguments[i] as? NameExpr)?.nameAsString != params[i].nameAsString })
            return null
        val param = params.singleOrNull { it.type.toString() == "Player" } ?: return null
        if (constructor.findAll(AssignExpr::class.java).any {
                (unwrap(it.target) as? NameExpr)?.nameAsString == param.nameAsString
            }) return null
        val other = unprovedParameterRead(host, unit, shadows, calls, includeLocalReferences = true, constructor = constructor)
        if (other != null) return ArgumentScope(pkg, emptyMap(), outside = other,
            reason = "A field or bound world reference is not a direct menu constructor parameter read")
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }) return null
        val reads = calls.filter { it.nameAsString == "level" }
        if (reads.isEmpty()) return null
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (call in reads) {
            val receiver = call.scope.orElse(null) as? NameExpr ?: return null
            if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                receiver.nameAsString != param.nameAsString || lexicalCallable(call) !== constructor ||
                lexicalType(receiver.nameAsString, call) !== param.type || isWithin(call, parent) ||
                call.findAncestor(LambdaExpr::class.java).isPresent) return null
            owners[call] = PLAYER
        }
        val scope = menuWitness(graph, main, parser, pkg, stars, menuShortNames + "MenuType") ?: return null
        return ArgumentScope(pkg, owners, menuOwners + scope + MENU_TYPE)
    }

    // PathfinderMob is not a generally allowed receiver. In particular a
    // project interface can shadow the imported Player with a member type or
    // introduce another getter. Close each such edge before considering a
    // read on the interaction parameter or on this exact instance.
    private const val PATH_MOB = "net.minecraft.world.entity.PathfinderMob"
    private const val INTERACTION_HAND = "net.minecraft.world.InteractionHand"
    private const val INTERACTION_RESULT = "net.minecraft.world.InteractionResult"
    private val interactionTypes = setOf(PATH_MOB, PLAYER, INTERACTION_HAND, INTERACTION_RESULT)
    private val interactionParents = interactionTypes + setOf(
        LIVING_ENTITY, ENTITY, "net.minecraft.world.entity.Mob",
        "net.minecraft.world.entity.Targeting", "net.minecraft.world.entity.Attackable",
        "net.minecraft.world.Nameable", "net.minecraft.world.level.entity.EntityAccess",
        "net.minecraft.commands.CommandSource", "java.lang.Override",
        "net.minecraftforge.common.extensions.IForgeLivingEntity",
        "net.minecraftforge.common.extensions.IForgeEntity",
        "net.minecraftforge.common.extensions.IForgePlayer",
        "net.minecraftforge.common.capabilities.CapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl",
        "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilitySerializable",
        "net.minecraftforge.common.util.INBTSerializable",
    )

    private fun interactionInterface(
        source: String, parser: JavaParser, pkg: String, name: String,
    ): Boolean {
        if ("\\u" in source || source.any(Character::isIdentifierIgnorable)) return false
        val result = parser.parse(source)
        if (!result.isSuccessful || result.result.isEmpty) return false
        val unit = result.result.get()
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        return type.isInterface && type.isPublic && type.nameAsString == name && type.annotations.isEmpty() &&
            type.extendedTypes.isEmpty() && type.typeParameters.isEmpty() && !hasMixin(unit) &&
            unit.packageDeclaration.orElse(null)?.nameAsString == pkg &&
            unit.imports.none { it.isStatic || it.isAsterisk } &&
            unit.findAll(TypeDeclaration::class.java).size == 1 &&
            type.methods.none { it.nameAsString in worldSlots || it.nameAsString == "mobInteract" }
    }

    private fun interactionScope(
        unit: CompilationUnit, path: Path, main: Path, graph: Map<Path, String>, parser: JavaParser,
        shadows: Set<String>, calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        if (!interactionTypes.all { singleType(unit, it) } || unit.imports.any {
                it.isStatic || it.isAsterisk || it.name.identifier == "Override"
            }) return null
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val folder = main.resolve(pkg.replace('.', '/'))
        if (host.isInterface || !host.isPublic || host.annotations.isNotEmpty() ||
            host.extendedTypes.singleOrNull()?.toString() != "PathfinderMob" ||
            folder.resolve(host.nameAsString + ".java") != path ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary) ||
            interactionTypes.any { it.substringAfterLast('.') in shadows } || "net" in shadows || "Override" in shadows ||
            host.methods.any { it.nameAsString in worldSlots }) return null
        val method = host.methods.singleOrNull { it.nameAsString == "mobInteract" } ?: return null
        val marker = method.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
        val args = method.parameters
        if (marker.nameAsString != "Override" || method.isStatic || !(method.isProtected || method.isPublic) ||
            method.receiverParameter.isPresent || method.body.isEmpty || method.type.toString() != "InteractionResult" ||
            args.size != 2 || args[0].type.toString() != "Player" || args[1].type.toString() != "InteractionHand" ||
            args.any { it.isVarArgs || it.annotations.isNotEmpty() || it.type.annotations.isNotEmpty() }) return null
        val param = args[0]
        if (method.findAll(AssignExpr::class.java).any {
                (unwrap(it.target) as? NameExpr)?.nameAsString == param.nameAsString
            }) return null
        val local = mutableSetOf<String>()
        for (face in host.implementedTypes) {
            val name = face.nameAsString
            if (face.toString() != name || !packageWord.matches(name) || !local.add(name) ||
                unit.imports.any { it.name.identifier == name }) return null
            val source = graph[folder.resolve("$name.java")] ?: return null
            if (!interactionInterface(source, parser, pkg, name)) return null
        }
        val activeCalls = calls.filter { it.nameAsString == "level" }
        val references = unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "level" }
        if (activeCalls.none { lexicalCallable(it) === method } && references.none { lexicalCallable(it) === method })
            return null
        val other = unprovedParameterRead(host, unit, shadows, calls, includeLocalReferences = true)
        if (other != null) return ArgumentScope(pkg, emptyMap(), outside = other,
            reason = "A field or bound world reference is not a direct interaction receiver")
        // A direct read on this has no Player type to trigger the ordinary
        // unresolved-parent diagnostic. Never silently leave a partial plan.
        fun unclosed(): ArgumentScope? {
            val direct = activeCalls.firstOrNull {
                it.arguments.isEmpty() && lexicalCallable(it) === method &&
                    (it.scope.orElse(null) as? ThisExpr)?.typeName?.isEmpty == true
            } ?: references.firstOrNull {
                lexicalCallable(it) === method && (it.scope as? ThisExpr)?.typeName?.isEmpty == true
            } ?: return null
            return ArgumentScope(pkg, emptyMap(), outside = direct,
                reason = "World reads on this interaction require direct, non-deferred receivers")
        }
        if (references.isNotEmpty()) return unclosed()
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (call in activeCalls) {
            if (call.arguments.isNotEmpty() || call.typeArguments.isPresent || lexicalCallable(call) !== method ||
                call.findAncestor(LambdaExpr::class.java).isPresent) return unclosed()
            val receiver = call.scope.orElse(null)
            owners[call] = when {
                receiver is NameExpr && receiver.nameAsString == param.nameAsString &&
                    lexicalType(receiver.nameAsString, call) === param.type -> PLAYER
                receiver is ThisExpr && receiver.typeName.isEmpty -> ENTITY
                else -> return unclosed()
            }
        }
        if (owners.isEmpty()) return null
        return ArgumentScope(pkg, owners, interactionParents + "$pkg.Override")
    }

    private fun argumentParent(
        unit: CompilationUnit, path: Path, main: Path, graph: Map<Path, String>, parser: JavaParser,
        shadows: Set<String>, calls: List<MethodCallExpr>,
    ): ArgumentScope? {
        val directEnum = unit.types.singleOrNull() as? EnumDeclaration
        if (directEnum != null) return enumParameters(directEnum, unit, path, main, shadows, calls)
        viewPlayer(unit, path, main, shadows, calls)?.let { return it }
        menuConstructor(unit, path, main, graph, parser, shadows, calls)?.let { return it }
        interactionScope(unit, path, main, graph, parser, shadows, calls)?.let { return it }
        val host = namedClass(unit) ?: return null
        if (host.extendedTypes.isEmpty())
            return anonymousArgument(unit, host, path, main, graph, parser, shadows, calls)
        val parent = host.extendedTypes.singleOrNull() ?: return null
        val name = parent.nameAsString
        if (parent.scope.isPresent || parent.typeArguments.isPresent || parent.annotations.isNotEmpty() ||
            name in shadows || name in implicitNames || !packageWord.matches(name)) return null
        val local = unit.packageDeclaration.get().nameAsString
        if (main.resolve(local.replace('.', '/')).resolve(host.nameAsString + ".java") != path) return null
        if (unit.imports.any { it.isStatic }) return null
        val itemStar = unit.imports.any { it.isAsterisk && it.nameAsString == ITEMS }
        if (itemStar && name !in toolBases) return null
        if (unit.imports.any { it.isAsterisk && it.nameAsString != "java.util" && it.nameAsString != ITEMS })
            return null
        val single = unit.imports.filter { !it.isAsterisk && it.name.identifier == name }
        val pkg = when {
            single.isNotEmpty() -> single.singleOrNull()?.name?.qualifier?.orElse(null)?.asString() ?: return null
            itemStar -> ITEMS
            unit.imports.any { it.isAsterisk } -> return null
            else -> local
        }
        if (itemStar && pkg != ITEMS) return null
        val reads = calls.filter { it.nameAsString == "level" }
        if (reads.isEmpty() || unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }) return null
        val owners = java.util.IdentityHashMap<MethodCallExpr, String>()
        for (read in reads) owners[read] = parameterOwner(read, host, unit, shadows) ?: return null
        if (name in toolBases && pkg == ITEMS)
            return toolPlayer(host, unit, local, shadows, name, reads, owners)
        // A BlockEntity is also a capability provider, not an Entity. The
        // world's owner here is the imported type of a method parameter;
        // never rename the container's own method or a similarly named field.
        if (name == "BlockEntity" && singleType(unit, BLOCK_ENTITY)) {
            if (blockArgumentHost(unit, path, main, shadows) !== host ||
                owners.values.any { it != PLAYER && it != LIVING_ENTITY })
                return null
            for (read in reads) {
                val method = lexicalCallable(read) as? MethodDeclaration ?: return null
                if (!method.isPublic || method.annotations.isNotEmpty()) return null
            }
            return ArgumentScope(pkg, owners, blockScopes)
        }
        if (name == "MobEffect" && singleType(unit, MOB_EFFECT))
            return effectTick(host, unit, local, shadows, reads, owners)
        if (pkg.split('.').any { !packageWord.matches(it) } ||
            listOf("java", "net.minecraft", "net.minecraftforge").any { pkg == it || pkg.startsWith("$it.") }) return null

        val text = graph[main.resolve(pkg.replace('.', '/')).resolve("$name.java")] ?: return null
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return null
        val parsed = parser.parse(text)
        if (!parsed.isSuccessful) return null
        val declaration = parsed.result.orElse(null) ?: return null
        val base = namedClass(declaration) ?: return null
        if (base.extendedTypes.isNotEmpty() || base.isFinal || base.nameAsString != name ||
            declaration.packageDeclaration.get().nameAsString != pkg) return null
        return ArgumentScope(pkg, owners)
    }

    // Limit field lookup to a direct method. In particular an outer field
    // does not constitute proof of the same name inside an anonymous slot.
    private fun menuField(
        call: MethodCallExpr, host: ClassOrInterfaceDeclaration,
    ): FieldDeclaration? {
        val method = lexicalCallable(call) as? MethodDeclaration ?: return null
        if (method.parentNode.orElse(null) !== host || method.isStatic) return null
        val receiver = call.scope.orElse(null) as? NameExpr ?: return null
        val name = receiver.nameAsString
        if (method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
        val declaration = host.fields.singleOrNull { f -> f.variables.any { it.nameAsString == name } } ?: return null
        val binding = declaration.variables.singleOrNull() ?: return null
        return declaration.takeIf { binding.type.asString() == "Player" && !it.isStatic }
    }

    private fun menuRead(
        call: MethodCallExpr, host: ClassOrInterfaceDeclaration, unit: CompilationUnit, shadows: Set<String>,
        demand: Boolean,
    ): Boolean {
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        val override = method.annotations.singleOrNull() ?: return false
        if (override !is MarkerAnnotationExpr || override.nameAsString != "Override" ||
            !method.isPublic || method.isStatic || method.body.isEmpty || method.receiverParameter.isPresent ||
            call.findAncestor(LambdaExpr::class.java).isPresent ||
            method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() }) return false
        val types = method.parameters.map { it.type.asString() }
        val result = method.type.asString()
        val scope = method.parentNode.orElse(null)
        if (demand && (scope !== host || method.nameAsString !in setOf("slotsChanged", "removed", "broadcastChanges")))
            return false
        if (scope === host) {
            val signature = when (method.nameAsString) {
                "broadcastChanges" -> result == "void" && types.isEmpty()
                "removed" -> result == "void" && types == listOf("Player")
                "slotsChanged" -> result == "void" && types == listOf("Container") && menuType(unit, CONTAINER, demand)
                "stillValid" -> result == "boolean" && types == listOf("Player")
                "clickMenuButton" -> result == "boolean" && types == listOf("Player", "int")
                "quickMoveStack" -> result == "ItemStack" && types == listOf("Player", "int") && singleType(unit, ITEM_STACK)
                else -> false
            }
            if (!signature) return false
            val field = menuField(call, host)
            if (field != null) return field.isPrivate && field.isFinal && field.annotations.isEmpty()
        } else {
            val slot = scope as? ObjectCreationExpr ?: return false
            if (slot.scope.isPresent || slot.typeArguments.isPresent || slot.type.asString() != "Slot" ||
                slot.arguments.size != 4 || !singleType(unit, SLOT) ||
                slot.anonymousClassBody.orElse(null)?.none { it === method } != false ||
                slot.findAncestor(ObjectCreationExpr::class.java).isPresent) return false
            when (method.nameAsString) {
                "onTake" -> if (result != "void" || types != listOf("Player", "ItemStack") ||
                    !singleType(unit, ITEM_STACK)) return false
                "mayPickup" -> if (result != "boolean" || types != listOf("Player")) return false
                else -> return false
            }
        }
        if (demand) {
            val binding = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return false
            return binding.type.asString() == "Player" && lexicalType(receiver.nameAsString, call) === binding.type
        }
        return directPlayerParameter(receiver.nameAsString, call, method, unit, shadows)
    }

    private fun directPlayerParameter(
        name: String, call: MethodCallExpr, method: MethodDeclaration, unit: CompilationUnit, shadows: Set<String>,
    ): Boolean {
        val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        val declared = parameter.type as? ClassOrInterfaceType ?: return false
        return !declared.scope.isPresent && lexicalType(name, call) === declared &&
            nativeOwner(declared, unit, shadows) == PLAYER
    }

    private fun exactEventType(type: Type?, unit: CompilationUnit, shadows: Set<String>): String? {
        val ref = type as? ClassOrInterfaceType ?: return null
        var segment: ClassOrInterfaceType? = ref
        while (segment != null) {
            if (segment.typeArguments.isPresent) return null
            segment = segment.scope.orElse(null)
        }
        val spelling = ref.nameWithScope
        if (spelling in eventTypes) return spelling.takeIf { nativePackageRootIsClear(unit, shadows) }
        val first = spelling.substringBefore('.')
        if (first in shadows) return null
        val imported = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == first
        } ?: return null
        return (imported.nameAsString + spelling.removePrefix(first)).takeIf { it in eventTypes }
    }

    // Both native Forge releases expose these exact descriptor pairs. Bind the
    // event's static type first; an unknown factory, inherited alias, or field
    // named "player" is not evidence of a native Event.
    private fun forgeEventMemberOwner(
        receiver: Expression, levelCall: MethodCallExpr, unit: CompilationUnit, shadows: Set<String>,
    ): String? {
        val selected = unwrap(receiver)
        val (eventSource, member) = when (selected) {
            is MethodCallExpr -> {
                if (selected.nameAsString != "getEntity" || selected.arguments.isNotEmpty() ||
                    selected.typeArguments.isPresent) return null
                (selected.scope.orElse(null) ?: return null) to selected.nameAsString
            }
            is FieldAccessExpr -> {
                if (selected.nameAsString != "player" || selected.typeArguments.isPresent) return null
                selected.scope to selected.nameAsString
            }
            else -> return null
        }
        val name = (unwrap(eventSource) as? NameExpr)?.nameAsString ?: return null
        return when (exactEventType(lexicalType(name, levelCall), unit, shadows)) {
            LIVING_TICK, USE_ITEM_FINISH -> "net.minecraft.world.entity.LivingEntity".takeIf { member == "getEntity" }
            PLAYER_TICK -> PLAYER.takeIf { member == "player" }
            else -> null
        }
    }

    private data class Edit(val start: Int, val end: Int, val replacement: String)

    private fun receiverType(receiver: Expression, call: MethodCallExpr): Type? {
        return when (val expr = unwrap(receiver)) {
            is NameExpr -> lexicalType(expr.nameAsString, call)
            is CastExpr -> expr.type
            is ThisExpr -> {
                if (expr.typeName.isPresent) return null
                var owner = call.parentNode.orElse(null)
                while (owner != null && owner !is TypeDeclaration<*>) {
                    if (anonymousBoundary(owner)) return null
                    owner = owner.parentNode.orElse(null)
                }
                val type = owner as? ClassOrInterfaceDeclaration ?: return null
                if (type.isInterface || type.methods.any {
                    it.parameters.isEmpty() && it.nameAsString in setOf("level", "getLevel")
                }) return null
                type.extendedTypes.singleOrNull()
            }
            else -> null
        }
    }

    private const val MIXIN = "org.spongepowered.asm.mixin"
    private val helperTypes = setOf("$MIXIN.Mixin", "$MIXIN.Unique", "$MIXIN.injection.Inject", "$MIXIN.injection.At")

    // No selector, handler, target owner, or inferred mixin receiver is
    // translated. Only the private helper's own imported Player parameter
    // emits the ordinary Player -> Entity call under both named and SRG APIs.
    private fun closedHelperMixin(unit: CompilationUnit, shadows: Set<String>): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic } || unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary)) return false

        fun imported(simple: String): String? = unit.imports.singleOrNull {
            !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simple
        }?.nameAsString?.takeUnless { simple in shadows }
        fun marker(annotation: AnnotationExpr?) = annotation is MarkerAnnotationExpr &&
            annotation.nameAsString == "Unique"

        if (imported("Mixin") != "$MIXIN.Mixin" || imported("Unique") != "$MIXIN.Unique") return false
        val mixin = type.annotations.singleOrNull { it.nameAsString == "Mixin" }
            as? SingleMemberAnnotationExpr ?: return false
        if (type.annotations.any { it !== mixin && it.nameAsString != "SuppressWarnings" }) return false
        val literal = mixin.memberValue as? ClassExpr ?: return false
        val target = literal.type as? ClassOrInterfaceType ?: return false
        if (target.scope.isPresent || target.typeArguments.isPresent ||
            (imported(target.nameAsString) ?: return false) in owners) return false

        // Every member must have one unambiguous role. The only injections
        // admitted alongside helpers are simple, literal HEAD handlers.
        var annotations = type.annotations.size + type.members.size
        for (member in type.members) {
            val annotation = member.annotations.singleOrNull() ?: return false
            when (member) {
                is FieldDeclaration -> if (!marker(annotation) || !member.isPrivate || !member.isStatic ||
                    !member.isFinal) return false
                is MethodDeclaration -> {
                    if (!member.isPrivate || member.isStatic || member.body.isEmpty) return false
                    if (marker(annotation)) continue
                    if (!member.type.isVoidType || !headInjection(annotation) ||
                        imported("Inject") != "$MIXIN.injection.Inject" ||
                        imported("At") != "$MIXIN.injection.At") return false
                    annotations++ // nested @At
                }
                else -> return false
            }
        }
        if (unit.findAll(AnnotationExpr::class.java).size != annotations ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in worldSlots }) return false

        // Close the entire unit before the ordinary owner loop, which skips
        // unbound receivers. A single open site must also hold earlier edits.
        return unit.findAll(MethodCallExpr::class.java).all { call ->
            if (call.nameAsString !in worldSlots) return@all true
            if (call.nameAsString != "level" || call.arguments.isNotEmpty() || call.typeArguments.isPresent)
                return@all false
            val receiver = call.scope.orElse(null) as? NameExpr ?: return@all false
            val helper = lexicalCallable(call) as? MethodDeclaration ?: return@all false
            if (!marker(helper.annotations.singleOrNull()) || helper.parentNode.orElse(null) !== type ||
                helper.findAll(LambdaExpr::class.java).isNotEmpty()) return@all false
            directPlayerParameter(receiver.nameAsString, call, helper, unit, shadows)
        }
    }

    private val worldSlots = setOf("level", "getLevel", "m_9236_")

    private fun headInjection(annotation: AnnotationExpr): Boolean {
        if (annotation !is NormalAnnotationExpr || annotation.nameAsString != "Inject") return false
        val pairs = annotation.pairs.associateBy { it.nameAsString }
        if (pairs.size != annotation.pairs.size || pairs.keys.any { it !in setOf("method", "at", "cancellable") })
            return false
        if ("cancellable" in pairs && pairs.getValue("cancellable").value !is BooleanLiteralExpr) return false
        val selector = (pairs["method"]?.value as? StringLiteralExpr)?.asString() ?: return false
        if (!Regex("""[A-Za-z_$][A-Za-z0-9_$]*""").matches(selector) ||
            selector in worldSlots || selector.startsWith("m_")) return false
        val at = pairs["at"]?.value as? SingleMemberAnnotationExpr ?: return false
        return at.nameAsString == "At" && (at.memberValue as? StringLiteralExpr)?.asString() == "HEAD"
    }

    private const val FISHING_HOOK = "net.minecraft.world.entity.projectile.FishingHook"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private const val CALLBACK = "$MIXIN.injection.callback.CallbackInfo"
    private val handlerTypes = helperTypes + setOf(BLOCK_POS, CALLBACK, "java.lang.Object",
        "net.minecraft.world.entity.projectile.Projectile", "net.minecraft.world.level.Level")

    // These selectors name one declared, non-static void method on each
    // owner in both named APIs. No descriptor parsing, wildcard selectors,
    // inherited callback targets, or mutations of remapping metadata.
    private val headRoles = listOf(ENTITY, LIVING_ENTITY, PLAYER, FISHING_HOOK)
        .associate { (it to "tick") to listOf(CALLBACK) } +
        ((FISHING_HOOK to "catchingFish") to listOf(BLOCK_POS, CALLBACK))

    private data class HeadReceiver(val owner: String, val packageObject: String)

    // A direct (Target)(Object)this alias is type-safe only for the precise
    // class literal and a non-escaping, single binding. Keep all other
    // handlers closed. This is a source proof, not an AP/refmap verifier.
    private fun closedHeadReceiver(unit: CompilationUnit, shadows: Set<String>): HeadReceiver? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(AnnotationExpr::class.java).size != 3 ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary) ||
            unit.findAll(LambdaExpr::class.java).isNotEmpty() ||
            unit.findAll(MethodReferenceExpr::class.java).isNotEmpty()) return null
        val imports = unit.imports.associate {
            it.nameAsString.substringAfterLast('.') to it.nameAsString
        }
        if (imports.size != unit.imports.size || imports.keys.any { it in shadows } ||
            imports["Mixin"] != "$MIXIN.Mixin" || imports["Inject"] != "$MIXIN.injection.Inject" ||
            imports["At"] != "$MIXIN.injection.At" || "Object" in shadows ||
            ("Object" in imports && imports["Object"] != "java.lang.Object")) return null
        fun imported(t: Type): String? {
            val ref = t as? ClassOrInterfaceType ?: return null
            if (ref.scope.isPresent || ref.typeArguments.isPresent) return null
            return imports[ref.nameAsString]
        }
        val mixin = type.annotations.singleOrNull() as? SingleMemberAnnotationExpr ?: return null
        if (mixin.nameAsString != "Mixin") return null
        val target = mixin.memberValue as? ClassExpr ?: return null
        val owner = imported(target.type) ?: return null
        val method = type.members.singleOrNull() as? MethodDeclaration ?: return null
        if (!method.isPrivate || method.modifiers.size != 1 || !method.type.isVoidType ||
            method.receiverParameter.isPresent || method.thrownExceptions.isNotEmpty()) return null
        val inject = method.annotations.singleOrNull() as? NormalAnnotationExpr ?: return null
        if (!headInjection(inject)) return null
        val selector = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr().asString()
        val signature = headRoles[owner to selector] ?: return null
        if (method.parameters.any { it.isVarArgs } || method.parameters.map { imported(it.type) } != signature ||
            method.parameters.map { it.nameAsString }.distinct().size != signature.size) return null

        val first = method.body.orElse(null)?.statements?.firstOrNull() as? ExpressionStmt ?: return null
        val decl = first.expression as? VariableDeclarationExpr ?: return null
        val variable = decl.variables.singleOrNull() ?: return null
        if (imported(variable.type) != owner) return null
        val outer = unwrap(variable.initializer.orElse(null) ?: return null) as? CastExpr ?: return null
        val inner = unwrap(outer.expression) as? CastExpr ?: return null
        val bridge = inner.type as? ClassOrInterfaceType ?: return null
        val self = unwrap(inner.expression) as? ThisExpr ?: return null
        if (imported(outer.type) != owner || bridge.nameWithScope != "Object" ||
            bridge.typeArguments.isPresent || self.typeName.isPresent ||
            unit.findAll(ThisExpr::class.java).size != 1) return null

        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in worldSlots }
        if (calls.isEmpty()) return null
        for (call in calls) {
            val receiver = call.scope.orElse(null) as? NameExpr ?: return null
            if (call.nameAsString != "level" || call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                receiver.nameAsString != variable.nameAsString ||
                lexicalType(receiver.nameAsString, call) !== variable.type) return null
        }
        // Every matching call consumes one distinct NameExpr. Any further
        // occurrence can be a reassignment, escape or alternate dispatch.
        if (method.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } != calls.size)
            return null
        return HeadReceiver(owner, "$pkg.Object")
    }

    private fun hasMixin(unit: CompilationUnit) =
        unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }

    // A mixin need not extend a game class in Java. Do not silently treat
    // a local injected override or a dynamic selector as a disjoint class.
    private fun unprovedSlot(unit: CompilationUnit): Boolean {
        if (unit.findAll(MethodDeclaration::class.java).any {
                it.nameAsString.substringAfterLast('$') in worldSlots && it.parameters.isEmpty()
            }) return true
        val exact = Regex("""(?:L[A-Za-z0-9_$/]+;)?([A-Za-z_$][A-Za-z0-9_$]*)(?:\([^)]*\).+)?""")
        return unit.findAll(MemberValuePair::class.java).any { pair ->
            if (pair.nameAsString in setOf("aliases", "prefix")) return@any true
            if (pair.nameAsString !in setOf("method", "target")) return@any false
            val selector = (pair.value as? StringLiteralExpr)?.asString() ?: return@any true
            val member = exact.matchEntire(selector)?.groupValues?.get(1) ?: return@any true
            member in worldSlots || member.startsWith("m_")
        }
    }

    /** The nested-build inventory is only a negative witness. It cannot
     * prove a type or a method binding. Accept a bare name with an explicit
     * declaration in this exact callable, or unqualified this in a direct
     * native subclass. No event chain, cast, inferred var or mixin here. */
    // This is a lexical host, never an Entity receiver. The stock
    // BlockEntity superclass + interface closure has no member type
    // named ServerPlayer or net on either API. Don't extend lexicalParents:
    // a direct static parameter says nothing about other scopes or calls.
    private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private val blockScopes = setOf(
        BLOCK_ENTITY, "java.lang.Object",
        "net.minecraftforge.common.extensions.IForgeBlockEntity",
        "net.minecraftforge.common.capabilities.CapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl",
        "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilitySerializable",
        "net.minecraftforge.common.util.INBTSerializable",
    )

    private fun staticBlockParameter(
        receiver: Expression, call: MethodCallExpr, unit: CompilationUnit, shadows: Set<String>,
    ): Boolean {
        if (receiver !is NameExpr || hasMixin(unit) || unit.imports.any { it.isStatic || it.isAsterisk }) return false
        if ("BlockEntity" in shadows || !singleType(unit, BLOCK_ENTITY) || !singleType(unit, SERVER_PLAYER)) return false
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || host.typeParameters.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.annotations.isNotEmpty() || host.extendedTypes.singleOrNull()?.asString() != "BlockEntity") return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        if (method.parentNode.orElse(null) !== host || !method.isStatic || method.typeParameters.isNotEmpty() ||
            method.annotations.isNotEmpty() || method.receiverParameter.isPresent || !method.body.isPresent) return false
        val param = method.parameters.singleOrNull() ?: return false
        return param.nameAsString == receiver.nameAsString && param.type.asString() == "ServerPlayer" &&
            param.annotations.isEmpty() && !param.isVarArgs && lexicalType(param.nameAsString, call) === param.type
    }

    // A source type is evidence only at its exact main-source declaration.
    // The inherited Entity accessor is virtual: eligible reads still require
    // the graph-wide slot and descendant checks before any file is written.
    private fun entityChildren(
        sources: Map<Path, String>, main: Path, parser: JavaParser,
    ): Set<String> {
        val children = linkedSetOf<String>()
        for ((path, source) in sources) {
            if (ENTITY !in source || "extends" !in source) continue
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: continue
            val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val name = type.nameAsString
            if (!type.isPublic || type.isInterface || type.annotations.isNotEmpty() ||
                type.typeParameters.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
                type.extendedTypes.singleOrNull()?.asString() != "Entity" ||
                path != main.resolve(pkg.replace('.', '/')).resolve("$name.java") ||
                unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "net" } ||
                !singleType(unit, ENTITY) || hasMixin(unit)) continue
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "Entity" } ||
                type.methods.any { it.nameAsString == "level" && it.parameters.isEmpty() }) continue
            children += "$pkg.$name"
        }
        return children
    }

    private val rendererImports = setOf(
        "net.minecraft.client.renderer.entity.EntityRenderer",
        "com.mojang.blaze3d.vertex.PoseStack",
        "net.minecraft.client.renderer.MultiBufferSource",
    )

    // EntityRenderer extends Object and contributes no inherited member types
    // on either API. Its erased render(Entity, ...) bridge dispatches to the
    // override below. That proof applies only to its own first parameter:
    // don't admit arbitrary method receivers or widen lexicalParents.
    private fun rendererParameter(unit: CompilationUnit, shadows: Set<String>): Parameter? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!type.isPublic || type.isInterface || type.annotations.isNotEmpty() || unit.packageDeclaration.isEmpty ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || type.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            shadows.any { it in setOf("java", "Override", "EntityRenderer", "PoseStack", "MultiBufferSource") } ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("Override", "java") } ||
            !rendererImports.all { singleType(unit, it) }) return null
        val parent = type.extendedTypes.singleOrNull() ?: return null
        if (parent.scope.isPresent || parent.nameAsString != "EntityRenderer") return null
        val entity = parent.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
        if (entity.scope.isPresent || entity.typeArguments.isPresent || entity.annotations.isNotEmpty()) return null
        val slot = type.methods.singleOrNull { it.nameAsString == "render" } ?: return null
        val marker = slot.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return null
        if (marker.nameAsString !in setOf("Override", "java.lang.Override") || slot.isStatic ||
            !slot.isPublic || !slot.type.isVoidType || slot.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
            slot.parameters.map { it.type.asString() } != listOf(
                entity.nameAsString, "float", "float", "PoseStack", "MultiBufferSource", "int",
            )) return null
        return slot.parameters.first()
    }

    private fun childReceiver(
        call: MethodCallExpr, unit: CompilationUnit, children: Set<String>, shadows: Set<String>,
        renderer: Parameter?,
    ): String? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val method = lexicalCallable(call) as? MethodDeclaration ?: return null
        if (type.isInterface || type.typeParameters.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            method.parentNode.orElse(null) !== type || method.typeParameters.isNotEmpty() ||
            method.receiverParameter.isPresent || !method.body.isPresent) return null
        val receiver = call.scope.orElse(null)
        if (receiver == null) {
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
            return type.nameAsString.takeIf { !method.isStatic && "$pkg.$it" in children }
        }

        // An unrelated package import on demand cannot displace a single
        // explicit import. A lexical type or an inherited member type can.
        if (receiver !is NameExpr) return null
        val parameter = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return null
        if (parameter !== renderer && (!method.isStatic || type.extendedTypes.isNotEmpty())) return null
        val binding = parameter.type as? ClassOrInterfaceType ?: return null
        val simple = binding.nameAsString
        if (parameter.isVarArgs || parameter.annotations.isNotEmpty() || binding.asString() != simple ||
            simple in shadows || lexicalType(receiver.nameAsString, call) !== binding) return null
        val imported = unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == simple } ?: return null
        return simple.takeIf { !imported.isStatic && imported.nameAsString in children }
    }

    private const val BASE_CONTAINER = "net.minecraft.world.level.block.entity.BaseContainerBlockEntity"
    private val containerScopes = blockScopes + setOf(
        BASE_CONTAINER, CONTAINER, "net.minecraft.world.Clearable", "net.minecraft.world.MenuProvider",
        "net.minecraft.world.Nameable", "net.minecraft.world.inventory.MenuConstructor",
    )

    // A container is only a lexical scope. Its own getLevel() is unrelated
    // to the Entity accessor. The inspected native hierarchy has no member
    // type called LivingEntity; a source parent can supply one even when the
    // subclass explicitly imports the native type.
    private fun containerClass(unit: CompilationUnit): ClassOrInterfaceDeclaration? {
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!top.isPublic || top.isInterface || top.implementedTypes.isNotEmpty() ||
            top.typeParameters.isNotEmpty() || top.annotations.isNotEmpty() || hasMixin(unit) ||
            unit.packageDeclaration.isEmpty || unit.imports.any { it.isStatic || it.isAsterisk }) return null
        val parent = top.extendedTypes.singleOrNull() ?: return null
        if (parent.asString() != parent.nameAsString) return null
        val reserved = setOf("net", "LivingEntity", "BaseContainerBlockEntity", parent.nameAsString)
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved }) return null
        return top
    }

    private fun containerHost(
        unit: CompilationUnit, graph: Map<Path, String>, main: Path, parser: JavaParser,
    ): ClassOrInterfaceDeclaration? {
        if (!singleType(unit, LIVING_ENTITY)) return null
        val host = containerClass(unit) ?: return null
        val simple = host.extendedTypes.single().nameAsString
        if (simple == "BaseContainerBlockEntity") return host.takeIf { singleType(unit, BASE_CONTAINER) }

        // At most one named project edge, resolved in production sources
        // only. The final whole-graph census also checks peer collisions.
        val imports = unit.imports.filter { it.name.identifier == simple }
        val pkg = if (imports.isEmpty()) unit.packageDeclaration.get().nameAsString
            else imports.singleOrNull()?.name?.qualifier?.orElse(null)?.asString() ?: return null
        val parent = graph[main.resolve(pkg.replace('.', '/')).resolve("$simple.java")] ?: return null
        val parsed = parser.parse(parent)
        if (!parsed.isSuccessful) return null
        val baseUnit = parsed.result.orElse(null) ?: return null
        val base = containerClass(baseUnit) ?: return null
        if (base.nameAsString != simple || baseUnit.packageDeclaration.get().nameAsString != pkg ||
            base.extendedTypes.single().nameAsString != "BaseContainerBlockEntity" ||
            !singleType(baseUnit, BASE_CONTAINER)) return null
        return host
    }

    private fun staticLivingRead(call: MethodCallExpr, host: ClassOrInterfaceDeclaration): Boolean {
        val name = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        if (method.parentNode.orElse(null) !== host || !method.isStatic ||
            method.typeParameters.isNotEmpty() || method.annotations.isNotEmpty() ||
            method.receiverParameter.isPresent || !method.body.isPresent ||
            call.findAncestor(LambdaExpr::class.java).isPresent) return false
        val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        return parameter.type.asString() == "LivingEntity" && !parameter.isVarArgs &&
            parameter.annotations.isEmpty() && lexicalType(name, call) === parameter.type
    }

    // This route parses Java 17. A package-on-demand result can also name
    // java.lang. Ask the running platform's index, never a class loader or
    // the project's class path. An absent or unusable index is not proof.
    private fun outsideImplicitLang(simple: String): Boolean {
        if (!simple.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) return false
        return try {
            if (Runtime.version().feature() != 17) return false
            val base = java.lang.module.ModuleFinder.ofSystem().findAll().singleOrNull {
                "java.lang" in it.descriptor().packages()
            } ?: return false
            if (base.descriptor().name() != "java.base" ||
                base.location().orElse(null)?.toString() != "jrt:/java.base") return false
            base.open().use { index ->
                index.find("java/lang/Object.class").isPresent && index.find("java/lang/$simple.class").isEmpty
            }
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    // A wildcard never establishes the receiver. Only a single imported
    // Entity parameter can qualify; the other import must itself account for
    // a unique public return interface physically declared in main. Peers
    // may invalidate this witness but must never supply it.
    private fun localResultDemand(
        receiver: Expression, call: MethodCallExpr, unit: CompilationUnit, owner: String,
        type: ClassOrInterfaceDeclaration, method: MethodDeclaration,
        graph: Map<Path, String>, main: Path, parser: JavaParser,
    ): Boolean {
        if (owner != ENTITY || !singleType(unit, ENTITY) || receiver !is NameExpr ||
            type.extendedTypes.isNotEmpty() || type.annotations.isNotEmpty() ||
            !method.isPublic || !method.isStatic || method.receiverParameter.isPresent ||
            !method.body.isPresent || call.findAncestor(LambdaExpr::class.java).isPresent) return false
        if (method.annotations.any { it !is MarkerAnnotationExpr || it.nameAsString != "Nullable" ||
                !singleType(unit, "org.jetbrains.annotations.Nullable") }) return false
        val param = method.parameters.singleOrNull() ?: return false
        if (param.nameAsString != receiver.nameAsString || param.isVarArgs || param.annotations.isNotEmpty() ||
            param.type.asString() != "Entity" || lexicalType(param.nameAsString, call) !== param.type) return false
        val star = unit.imports.singleOrNull { it.isAsterisk } ?: return false
        val pkg = star.nameAsString
        val own = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val result = method.type as? ClassOrInterfaceType ?: return false
        val simple = result.nameAsString
        if (pkg == own || pkg == "java.lang" || pkg == ENTITY.substringBeforeLast('.') ||
            result.scope.isPresent || result.typeArguments.isPresent || result.annotations.isNotEmpty() ||
            unit.imports.any { !it.isAsterisk && it.name.identifier == simple } ||
            !outsideImplicitLang(simple)) return false
        val target = main.resolve(pkg.replace('.', '/')).resolve("$simple.java")
        if (target !in graph) return false
        var proved = false
        for ((path, source) in graph) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) return false
            val member = parsed.result.orElse(null) ?: return false
            val packageName = member.packageDeclaration.orElse(null)?.nameAsString ?: return false
            if (packageName == "java.lang") return false
            for (declaration in member.types) {
                val qualified = packageName + "." + declaration.nameAsString
                if (pkg == qualified || pkg.startsWith("$qualified.")) return false
            }
            for (declaration in member.findAll(TypeDeclaration::class.java)) {
                if (declaration.nameAsString == "Entity") return false
                if (declaration.nameAsString != simple) continue
                if (proved || path != target || packageName != pkg ||
                    declaration !== member.types.singleOrNull() || declaration !is ClassOrInterfaceDeclaration ||
                    !declaration.isInterface || !declaration.isPublic || declaration.typeParameters.isNotEmpty() ||
                    declaration.extendedTypes.isNotEmpty() || declaration.annotations.isNotEmpty() || hasMixin(member)) return false
                proved = true
            }
            if (member.findAll(TypeParameter::class.java).any { it.nameAsString == simple }) return false
        }
        return proved
    }

    private fun simpleNestedReceiver(
        receiver: Expression, call: MethodCallExpr, unit: CompilationUnit, owner: String,
        graph: Map<Path, String>, main: Path, parser: JavaParser,
    ): Boolean {
        if (owner != ENTITY && owner != SERVER_PLAYER || hasMixin(unit)) return false
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (type.isInterface || type.implementedTypes.isNotEmpty() || type.typeParameters.isNotEmpty()) return false
        val method = lexicalCallable(call) as? MethodDeclaration ?: return false
        if (method.parentNode.orElse(null) !== type || method.typeParameters.isNotEmpty()) return false

        val simple = owner.substringAfterLast('.')
        if (unit.imports.any { it.isStatic }) return false
        if (unit.imports.singleOrNull { it.name.identifier == simple }?.nameAsString != owner) return false
        val binding = receiverType(receiver, call) as? ClassOrInterfaceType ?: return false
        if (binding.nameWithScope != simple || binding.typeArguments.isPresent || binding.annotations.isNotEmpty())
            return false
        if (unit.imports.any { it.isAsterisk })
            return localResultDemand(receiver, call, unit, owner, type, method, graph, main, parser)
        if (receiver is ThisExpr) return !method.isStatic && owner == ENTITY &&
            receiver.typeName.isEmpty && type.extendedTypes.singleOrNull() === binding
        if (receiver !is NameExpr || type.extendedTypes.isNotEmpty()) return false

        // receiverType already proves lexical scope and uniqueness. Exclude
        // lambda and catch parameters and enhanced-loop bindings as well.
        if (method.parameters.any { it.type === binding }) return true
        val variable = binding.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        return variable.initializer.isPresent && declaration.variables.size == 1 &&
            declaration.parentNode.orElse(null) is ExpressionStmt
    }

    // BlockEntity and Entity are siblings on both native APIs. A bare
    // interface signature has no dispatch code, but its implementations
    // can. Prove the interface AND every possible local implementation.
    private fun singleType(unit: CompilationUnit, qualified: String): Boolean {
        val name = qualified.substringAfterLast('.')
        val single = unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == name }
        return single != null && !single.isStatic && single.nameAsString == qualified
    }

    private fun worldContract(unit: CompilationUnit, slot: MethodDeclaration): String? {
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!top.isInterface || top !== slot.parentNode.orElse(null) || top.extendedTypes.isNotEmpty() ||
            top.typeParameters.isNotEmpty() || top.annotations.isNotEmpty() || hasMixin(unit)) return null
        if (slot.nameAsString != "getLevel" || slot.body.isPresent || slot.receiverParameter.isPresent ||
            slot.typeParameters.isNotEmpty() || slot.thrownExceptions.isNotEmpty() ||
            slot.modifiers.any { it.keyword.asString() !in setOf("public", "abstract") }) return null
        if (slot.annotations.any { it !is MarkerAnnotationExpr || it.nameAsString != "Nullable" ||
                !singleType(unit, "org.jetbrains.annotations.Nullable") }) return null
        if (slot.type.asString() != "Level" || !singleType(unit, "net.minecraft.world.level.Level")) return null
        val pkg = unit.packageDeclaration.orElse(null) ?: return null
        return pkg.nameAsString + "." + top.nameAsString
    }

    private fun blockOnly(graph: Map<Path, String>, parser: JavaParser, contract: String): Boolean {
        val simple = contract.substringAfterLast('.')
        val root = contract.substringBefore('.')
        val reserved = setOf("net", "org", "Level", "Nullable", "BlockEntity", "Entity", "CapabilityProvider", root)
        if (simple in reserved) return false
        var declarations = 0
        var implementations = 0
        for (source in graph.values) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) return false
            val unit = parsed.result.orElse(null) ?: return false
            for (type in unit.findAll(TypeDeclaration::class.java)) {
                if (type.nameAsString in reserved) return false
                if (type.nameAsString == simple) declarations++
            }
            if (unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved || it.nameAsString == simple })
                return false
            // Every bare or qualified spelling is a possible edge. Never
            // infer a connection from a package suffix, filename or wildcard.
            if (unit.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == simple } ||
                unit.findAll(RecordDeclaration::class.java).any { r -> r.implementedTypes.any { it.nameAsString == simple } } ||
                unit.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)
                    .any { e -> e.implementedTypes.any { it.nameAsString == simple } }) return false
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.extendedTypes.any { it.nameAsString == simple }) return false
                val ref = type.implementedTypes.firstOrNull { it.nameAsString == simple } ?: continue
                if (type !== unit.types.singleOrNull() || type.isInterface || type.typeParameters.isNotEmpty() ||
                    type.annotations.isNotEmpty() || type.implementedTypes.size != 1 || hasMixin(unit)) return false
                if (type.extendedTypes.singleOrNull()?.asString() != "BlockEntity" ||
                    !singleType(unit, "net.minecraft.world.level.block.entity.BlockEntity")) return false
                if (unit.imports.any { it.isStatic || !it.isAsterisk && it.name.identifier == root }) return false
                if (ref.asString() == simple) {
                    val same = unit.packageDeclaration.orElse(null)?.nameAsString == contract.substringBeforeLast('.')
                    val named = unit.imports.any { !it.isAsterisk && it.name.identifier == simple }
                    if (named && !singleType(unit, contract) || !named && !same) return false
                } else if (ref.asString() != contract) return false
                implementations++
            }
        }
        return declarations == 1 && implementations > 0
    }

    // A same-spelled declaration need not be a virtual Entity slot. Never
    // use it to infer a receiver: this only excludes a proven non-override
    // from the project-wide conflict check. In particular, do not skip
    // checking the other members of the declaring class or its siblings.
    private fun disjointGetter(unit: CompilationUnit, slot: MethodDeclaration): Boolean {
        if (slot.nameAsString != "getLevel" || !slot.isPublic || slot.body.isEmpty || slot.type.isVoidType ||
            slot.receiverParameter.isPresent || slot.typeParameters.isNotEmpty() ||
            slot.thrownExceptions.isNotEmpty() || hasMixin(unit)) return false
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val host = slot.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (top.isInterface || top.annotations.isNotEmpty() || host.isInterface ||
            host.extendedTypes.isNotEmpty() || host.typeParameters.isNotEmpty() ||
            host.annotations.isNotEmpty()) return false
        // Static methods on a plain top-level holder never override a getter.
        if (slot.isStatic) return host === top && host.implementedTypes.isEmpty() &&
            slot.modifiers.size == 2 && slot.annotations.isEmpty()
        // No superclass, no enclosing instance, and a primitive result.
        // The identity of the implemented interface is NOT a type witness.
        return host.parentNode.orElse(null) === top && host.isPrivate && host.isStatic &&
            host.implementedTypes.size == 1 && host.modifiers.size == 2 &&
            slot.type.asString() == "int" && slot.modifiers.size == 1 &&
            slot.annotations.size <= 1 && slot.annotations.all {
                it is MarkerAnnotationExpr && it.nameAsString in setOf("Override", "java.lang.Override")
            }
    }

    private const val MODELS = "net.minecraft.client.model"
    private val modelTargets = setOf("$MODELS.PlayerModel", "$MODELS.HumanoidModel")
    private val modelImports = setOf(
        "$MODELS.AgeableListModel", LIVING_ENTITY, "$MIXIN.Mixin",
        "$MIXIN.injection.Inject", "$MIXIN.injection.At", CALLBACK,
    )
    private val modelOwners = modelTargets + modelImports + setOf(
        "$MODELS.EntityModel", "$MODELS.Model", "$MODELS.ArmedModel", "$MODELS.HeadedModel",
        "$MIXIN.Shadow", "java.lang.Object",
    )

    // REMAP precedes selector parsing: stripping '*' and accepting any
    // non-world spelling is not proof. A literal model target confines the
    // lookup to its methods even with a remapped overload selector. Both
    // named hierarchies terminate at Model -> Object, not Entity. Do not
    // rewrite this unit or claim its injection is valid at runtime.
    private fun modelOverload(unit: CompilationUnit): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (type.isInterface || !type.isAbstract || !type.isPublic || type.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any(::anonymousBoundary)) return false
        val mixin = type.annotations.singleOrNull() as? SingleMemberAnnotationExpr ?: return false
        val literal = mixin.memberValue as? ClassExpr ?: return false
        if (mixin.nameAsString != "Mixin" || modelTargets.none {
                literal.type.asString() == it.substringAfterLast('.') && singleType(unit, it)
            } || !modelImports.all { singleType(unit, it) }) return false
        val param = type.typeParameters.singleOrNull() ?: return false
        val name = param.nameAsString
        if (modelOwners.any { it.substringAfterLast('.') in setOf(name, type.nameAsString) } ||
            param.typeBound.singleOrNull()?.asString() != "LivingEntity" ||
            type.extendedTypes.singleOrNull()?.asString() != "AgeableListModel<$name>") return false
        val hook = type.methods.singleOrNull() ?: return false
        if (!hook.isPrivate || hook.modifiers.size != 1 || hook.body.isEmpty || !hook.type.isVoidType ||
            hook.receiverParameter.isPresent || hook.typeParameters.isNotEmpty() || hook.thrownExceptions.isNotEmpty() ||
            hook.nameAsString.substringAfterLast('$') in worldSlots ||
            hook.parameters.any { it.isVarArgs } ||
            hook.parameters.map { it.type.asString() } !=
                listOf(name, "float", "float", "float", "float", "float", "CallbackInfo")) return false
        val inject = hook.annotations.singleOrNull() as? NormalAnnotationExpr ?: return false
        if (inject.nameAsString != "Inject" || inject.pairs.size != 2) return false
        val pairs = inject.pairs.associate { it.nameAsString to it.value }
        if ((pairs["method"] as? StringLiteralExpr)?.asString() != "setupAnim*") return false
        val at = pairs["at"] as? SingleMemberAnnotationExpr ?: return false
        val point = (at.memberValue as? StringLiteralExpr)?.asString()
        if (at.nameAsString != "At" || point !in setOf("HEAD", "RETURN")) return false
        if (type.members.size != type.fields.size + 1 ||
            unit.findAll(AnnotationExpr::class.java).size != type.fields.size + 3) return false
        for (field in type.fields) {
            val marker = field.annotations.singleOrNull() as? MarkerAnnotationExpr ?: return false
            if (!field.isPrivate || field.isStatic || marker.nameAsString != "Shadow" ||
                !singleType(unit, "$MIXIN.Shadow") ||
                field.variables.singleOrNull()?.initializer?.isEmpty != true) return false
        }
        return unit.findAll(MethodCallExpr::class.java).none { it.nameAsString in worldSlots } &&
            unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in worldSlots }
    }

    private fun graphConflict(
        graph: Map<Path, String>, root: Path, parser: JavaParser,
        nested: Forge1192JavaSources.CoordinateWitness?, checkBlockScopes: Boolean,
        parentPackages: Set<String>,
    ): String? {
        // A conventional BlockEntity host needs exactly the same negative
        // declaration and dispatch witness as the nested build before any write.
        val main = root.resolve("src/main/java")
        val blockedModelOwner by lazy(LazyThreadSafetyMode.NONE) {
            Forge1192NativeOwnerCensus.conflict(root, modelOwners) != null
        }
        val checkAllSlots = nested != null || checkBlockScopes || parentPackages.isNotEmpty()
        val declared = mutableSetOf<String>()
        var contract: String? = null
        for ((file, source) in graph) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return "unparsed Java source in $file"
            val unit = parsed.result.get()
            if (checkAllSlots || !file.startsWith(main)) {
                val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
                    ?: return "unpackaged peer source in $file"
                val project = nested?.builds?.singleOrNull { file.startsWith(it) }
                val src = project?.resolve("src") ?: main.parent.parent
                val peer = src.resolve(src.relativize(file).getName(0)).resolve("java")
                if (peer.resolve(pkg.replace('.', '/')) != file.parent)
                    return "peer package does not match source location in $file"
                if (checkAllSlots) {
                    for (type in unit.types) {
                        val name = "$pkg.${type.nameAsString}"
                        val masksParent = parentPackages.any {
                            it == name || it.startsWith("$name.") || it.substringBefore('.') == type.nameAsString
                        }
                        if (masksParent) return "a project type shadows a superclass package in $file"
                        if (!declared.add(name))
                            return "duplicate top-level type in $file"
                    }
                    for (method in unit.findAll(MethodDeclaration::class.java)) {
                        if (method.parameters.isNotEmpty() || method.nameAsString !in worldSlots) continue
                        if (nested == null && disjointGetter(unit, method)) continue
                        val claim = worldContract(unit, method)
                        if (claim == null || contract != null)
                            return "unresolved world accessor declaration in $file"
                        contract = claim
                    }
                }
            }
            if (hasMixin(unit) && unprovedSlot(unit) &&
                (nested != null || !modelOverload(unit) || blockedModelOwner))
                return "unresolved mixin world accessor in $file"
        }
        if (contract != null && !blockOnly(graph, parser, contract))
            return "unproved world accessor implementor for $contract"
        return null
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val sources = Forge1192JavaSources.readSources(projectDir)
        val conventional = Forge1192JavaSources.snapshotWithPeers(projectDir)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(projectDir) else null
        val graph = conventional ?: nested?.java
        val main = projectDir.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val refusals = mutableListOf<RuleRefusal>()
        val changes = mutableListOf<Change>()
        val pending = linkedMapOf<Path, String>()
        val dispatchRoots = linkedSetOf<String>()
        var openNativeFamily = false
        var checkLiquidHierarchy = false
        var checkBlockScopes = false
        var checkContainerScopes = false
        var checkChildren = false
        val children = if (graph == null) emptySet() else entityChildren(sources, main, parser)
        var checkHelperTypes = false
        val menuScopes = linkedSetOf<String>()
        val parentPackages = linkedSetOf<String>()
        val nativeParents = linkedSetOf<String>()
        val livingScopes = linkedSetOf<String>()
        val rendererScopes = linkedSetOf<String>()
        val handlerObjects = linkedSetOf<String>()
        candidate@ for ((path, before) in sources) {
            val maybeMenu = "AbstractContainerMenu" in before && PLAYER.substringBeforeLast('.') in before
            if ("level" !in before || (!maybeMenu && owners.none { it in before } &&
                    eventTypes.none { it.substringBeforeLast('.') in before } && children.none { it in before })) continue
            val parsed = parser.parse(before)
            fun fail(line: Int = 1) = PassResult(name, emptyList(),
                errors = listOf("Unproved native Entity world-access token at $path:$line"))
            if (!parsed.isSuccessful || parsed.result.isEmpty) return fail()
            val unit = parsed.result.get()
            val shadows = (unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }).toSet()
            val starts = listOf(0) + before.indices.filter { before[it] == '\n' }.map { it + 1 }
            val fileChanges = mutableListOf<Change>()
            val roots = linkedSetOf<String>()
            var broad = false
            var liquidScope = false
            var blockScope = false
            val mixin = hasMixin(unit)
            val closedHelper = mixin && closedHelperMixin(unit, shadows)
            val handler = if (mixin && !closedHelper) closedHeadReceiver(unit, shadows) else null
            val edits = mutableListOf<Edit>()
            val calls = unit.findAll(MethodCallExpr::class.java)
            if (conventional != null && !mixin && "\\u" !in before && before.none(Character::isIdentifierIgnorable)) {
                val blockHost = blockArgumentHost(unit, path, main, shadows)
                if (blockHost != null) {
                    val outside = unprovedParameterRead(blockHost, unit, shadows, calls)
                    if (outside != null) {
                        refusals += RuleRefusal(ID, path, outside.begin.orElse(null)?.line ?: return fail(),
                            "A block entity field or bound world reference is not a direct Entity parameter read")
                        continue@candidate
                    }
                }
            }
            val enumHost = unit.types.singleOrNull() as? EnumDeclaration
            if (enumHost != null && conventional != null && !mixin && "\\u" !in before &&
                before.none(Character::isIdentifierIgnorable) && plainEnum(enumHost, unit, path, main, shadows)) {
                val outside = unprovedParameterRead(enumHost, unit, shadows, calls)
                if (outside != null) {
                    refusals += RuleRefusal(ID, path, outside.begin.orElse(null)?.line ?: return fail(),
                        "An enum field or bound world reference is not a direct Entity parameter read")
                    continue@candidate
                }
            }
            // Reject a deferred read before planning any edits in this
            // unit. A Mixin cast through Object is a lexical type witness,
            // never a proof that a virtual accessor or remap is safe.
            val aliases = java.util.IdentityHashMap<MethodCallExpr, String>()
            if ("var" in before) {
                for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (ref.identifier != "level" || castAlias(ref, ref.scope, unit, shadows) == null) continue
                    val line = ref.begin.orElse(null)?.line ?: return fail()
                    refusals += RuleRefusal(ID, path, line, INFERRED_REFERENCE)
                    continue@candidate
                }
                for (call in calls) {
                    if (call.nameAsString != "level" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                    val receiver = call.scope.orElse(null) ?: continue
                    val cast = castAlias(call, receiver, unit, shadows) ?: continue
                    if (mixin || conventional == null || "\\u" in before || before.any(Character::isIdentifierIgnorable) ||
                        !guardedAlias(call, unit, shadows)) {
                        val line = call.name.begin.orElse(null)?.line ?: return fail()
                        refusals += RuleRefusal(ID, path, line, if (mixin)
                            "World access inside a mixin requires its own remapping proof" else INFERRED_READ)
                        continue@candidate
                    }
                    aliases[call] = cast
                }
            }
            val living = if (conventional != null && !mixin && "LivingEntity" in before &&
                "\\u" !in before && before.none(Character::isIdentifierIgnorable))
                guardedLivingScopes(projectDir, unit, shadows, calls) else null
            val memberPlayers = if (conventional != null && !mixin && "\\u" !in before &&
                before.none(Character::isIdentifierIgnorable) && calls.any { it.nameAsString == "level" })
                memberPlayerScopes(unit, shadows, calls) else null
            val demand = if (maybeMenu && graph != null && calls.any { it.nameAsString == "level" })
                menuDemand(unit, graph, main, parser) else null
            val menu = if (graph != null) menuHost(unit, shadows, demand != null) else null
            // A receiver may look like a field in one callback and be a
            // parameter in another. Do not publish a subset of this plan.
            val closedMenu = menu != null &&
                unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "level" } &&
                calls.all { it.nameAsString != "level" || it.arguments.isEmpty() && !it.typeArguments.isPresent &&
                    menuRead(it, menu, unit, shadows, demand != null) }
            val container = graph?.let { containerHost(unit, it, main, parser) }
            val argumentScope = if (conventional != null && !mixin && "\\u" !in before &&
                before.none(Character::isIdentifierIgnorable) && (calls.any { it.nameAsString == "level" } ||
                    unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" }))
                argumentParent(unit, path, main, conventional, parser, shadows, calls) else null
            val outside = argumentScope?.outside
            if (outside != null) {
                refusals += RuleRefusal(ID, path, outside.begin.orElse(null)?.line ?: return fail(),
                    requireNotNull(argumentScope).reason
                        ?: "A field or bound world reference is not a direct anonymous callback parameter read")
                continue@candidate
            }
            val closedContainer = container != null &&
                unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "level" } &&
                calls.all { it.nameAsString != "level" || it.arguments.isEmpty() && !it.typeArguments.isPresent &&
                    staticLivingRead(it, container) }
            // Equal-looking calls in distinct lexical scopes can have different
            // bindings. Match the actual parsed nodes, not structural equality.
            val renderer = if (children.isNotEmpty() && !mixin) rendererParameter(unit, shadows) else null
            val childReads = java.util.IdentityHashMap<MethodCallExpr, String>()
            if (children.isNotEmpty() && !mixin && unit.imports.none { it.isStatic }) {
                for (call in calls) {
                    if (call.nameAsString != "level" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                    childReceiver(call, unit, children, shadows, renderer)?.let { childReads[call] = it }
                }
            }
            if (childReads.isNotEmpty()) {
                val unclosed = unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "level" } ||
                    calls.any { call ->
                        if (call.nameAsString != "level") return@any false
                        val self = call.scope.orElse(null) as? ThisExpr
                        call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                            call.findAncestor(LambdaExpr::class.java).isPresent ||
                            (call !in childReads && (self == null || self.typeName.isPresent ||
                                lexicalCallable(call)?.parentNode?.orElse(null) !== unit.types.singleOrNull() ||
                                nativeOwner(receiverType(self, call), unit, shadows) != ENTITY))
                    }
                if (unclosed) {
                    val line = calls.first { it in childReads }.name.begin.orElse(null)?.line ?: return fail()
                    refusals += RuleRefusal(ID, path, line,
                        "A project Entity receiver requires direct reads without deferred calls or method references")
                    continue@candidate
                }
            }
            for (call in calls) {
                if (call.nameAsString != "level" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                val receiver = call.scope.orElse(null)
                val child = childReads[call]
                val field = menu != null && menuField(call, menu) != null
                val owner = aliases[call] ?: when {
                    child != null -> ENTITY
                    receiver is ThisExpr && argumentScope?.owners?.get(call) == ENTITY -> ENTITY
                    receiver == null -> continue
                    living != null -> LIVING_ENTITY
                    memberPlayers != null || field || (closedMenu && demand != null) -> PLAYER
                    else -> nativeOwner(receiverType(receiver, call), unit, shadows)
                        ?: flowingType(receiver, call)?.let { candidate ->
                            val bindingOwner = nativeOwner(candidate.type, unit, shadows)
                            bindingOwner?.takeIf { it == SERVER_PLAYER || (candidate.pattern && it in provedPatternOwners) }
                        }
                        ?: forgeEventMemberOwner(receiver, call, unit, shadows)
                        ?: continue
                }
                if (owner == SERVER_PLAYER && !nativePackageRootIsClear(unit, shadows)) continue
                val at = call.name.range.orElse(null) ?: return fail()
                // Lexical ambiguity is local to this unit: discard its full
                // edit plan. Dispatch ambiguity still rejects the entire graph.
                val liquid = receiver != null && owner == PLAYER && directLiquidPlayer(receiver, call, unit, shadows)
                val block = graph != null && receiver != null && owner == SERVER_PLAYER &&
                    staticBlockParameter(receiver, call, unit, shadows)
                val ownCall = (closedHelper && owner == PLAYER) || handler?.owner == owner
                val menuPlayer = owner == PLAYER && (closedMenu || memberPlayers != null)
                val containerLiving = owner == LIVING_ENTITY && closedContainer
                val argument = argumentScope?.owners?.get(call) == owner
                val rendered = child != null && renderer != null && receiver is NameExpr &&
                    renderer.nameAsString == receiver.nameAsString && lexicalCallable(call) === renderer.parentNode.orElse(null)
                if ((mixin && !ownCall) || (!rendered && !menuPlayer && !liquid && !block &&
                        !containerLiving && !argument && !clearAncestors(call, unit, shadows))) {
                    refusals += RuleRefusal(ID, path, at.begin.line, if (mixin)
                        "World access inside a mixin requires its own remapping proof"
                        else "An inherited type may shadow the native world-access owner")
                    continue@candidate
                }
                if (nested != null && child == null && !block && !menuPlayer && !containerLiving &&
                    (receiver == null || !simpleNestedReceiver(receiver, call, unit, owner, nested.java, main, parser))) {
                    refusals += RuleRefusal(ID, path, at.begin.line,
                        "Nested world access requires a direct native Entity or ServerPlayer binding")
                    continue@candidate
                }
                if (living != null) livingScopes.addAll(living)
                if (menuPlayer) {
                    menuScopes += unit.packageDeclaration.get().nameAsString + ".Override"
                    if (demand != null) menuScopes.addAll(demand)
                    if (memberPlayers != null) menuScopes.addAll(memberPlayers)
                }
                liquidScope = liquidScope || liquid
                blockScope = blockScope || block || containerLiving
                val offset = (starts.getOrNull(at.begin.line - 1) ?: return fail(at.begin.line)) + at.begin.column - 1
                if (offset !in 0..before.length - 5 || before.substring(offset, offset + 5) != "level") return fail(at.begin.line)
                // A call on this can only dispatch to the declaring class or
                // its own subclasses, never to another sibling of its parent.
                // Broad receivers can dispatch through an unlisted SDK base.
                if (child != null) {
                    roots += child
                } else if (receiver != null && unwrap(receiver) is ThisExpr) {
                    val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        ?: return fail(at.begin.line)
                    roots += enclosing.nameAsString
                } else if (owner.substringAfterLast('.') in playerRoots) {
                    roots += playerRoots
                } else {
                    roots += owner.substringAfterLast('.')
                    broad = true
                }
                edits += Edit(offset, offset + 5, "getLevel")
                if (owner == SERVER_PLAYER) {
                    val scope = receiver?.range?.orElse(null) ?: return fail(at.begin.line)
                    val tokens = receiver.tokenRange.orElse(null) ?: return fail(at.begin.line)
                    val first = (starts.getOrNull(scope.begin.line - 1) ?: return fail(at.begin.line)) + scope.begin.column - 1
                    val last = (starts.getOrNull(scope.end.line - 1) ?: return fail(at.begin.line)) + scope.end.column
                    if (first !in 0 until last || last > offset ||
                        !before.startsWith(tokens.begin.text, first) ||
                        !before.startsWith(tokens.end.text, last - tokens.end.text.length)) return fail(at.begin.line)
                    edits += Edit(first, first, "(($ENTITY) ")
                    edits += Edit(last, last, ")")
                }
                fileChanges += Change(path, at.begin.line, "Restore native Entity world accessor", "level",
                    if (owner == SERVER_PLAYER) "getLevel through Entity (Level return)" else "getLevel",
                    Confidence.HIGH, ID)
            }
            if (edits.isEmpty()) continue
            val output = StringBuilder(before)
            var previous = before.length
            for (edit in edits.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end })) {
                if (edit.end > previous) return fail()
                output.replace(edit.start, edit.end, edit.replacement)
                previous = edit.start
            }
            pending[path] = output.toString()
            changes += fileChanges
            dispatchRoots += roots
            openNativeFamily = openNativeFamily || broad
            checkLiquidHierarchy = checkLiquidHierarchy || liquidScope
            checkBlockScopes = checkBlockScopes || blockScope
            checkContainerScopes = checkContainerScopes || closedContainer
            if (argumentScope != null) {
                parentPackages += argumentScope.parentPackage
                nativeParents += argumentScope.nativeParents
            }
            checkChildren = checkChildren || childReads.isNotEmpty()
            if (renderer != null && childReads.isNotEmpty()) {
                rendererScopes += rendererImports
                rendererScopes += "java.lang.Override"
                rendererScopes += unit.packageDeclaration.get().nameAsString + ".Override"
            }
            checkHelperTypes = checkHelperTypes || closedHelper
            if (handler != null) handlerObjects += handler.packageObject
        }
        if (pending.isNotEmpty()) {
            val checkedParents = (if (checkLiquidHierarchy) lexicalParents + liquidHierarchy else lexicalParents) +
                (if (checkBlockScopes) blockScopes else emptySet()) +
                (if (checkContainerScopes) containerScopes else emptySet()) + rendererScopes + livingScopes +
                (if (parentPackages.isNotEmpty()) setOf("java.lang.Object") else emptySet()) + nativeParents +
                (if (checkHelperTypes) helperTypes else emptySet()) +
                (if (menuScopes.isNotEmpty()) menuOwners + menuScopes else emptySet()) +
                (if (handlerObjects.isNotEmpty()) handlerTypes + handlerObjects else emptySet())
            val conflict = if (graph == null || graph.filterKeys { it.startsWith(main) } != sources)
                "open, linked, or changed Java graph"
            // Report a replaced SDK class before a peer-layout mismatch at
            // the same path. Both conditions still hold the entire graph.
            else Forge1192NativeOwnerCensus.conflict(projectDir, checkedParents + eventTypes + "java.lang.Record",
                dispatchRoots, setOf("level", "getLevel"), closedJavaTree = false, openNativeFamily = openNativeFamily)
                ?: graphConflict(graph, projectDir, parser, nested,
                    checkBlockScopes || menuScopes.isNotEmpty() || livingScopes.isNotEmpty() || checkChildren,
                    parentPackages)
            if (conflict != null) {
                val first = changes.first()
                return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, first.file, first.line,
                    "Cannot prove the native world-access owner: $conflict")))
            }
            if (write) {
                val published = if (nested != null)
                    Forge1192JavaSources.publishCoordinates(projectDir, nested, pending)
                else graph != null && Forge1192JavaSources.publishMainWithPeers(projectDir, graph, pending)
                if (!published)
                    return PassResult(name, emptyList(), errors = listOf("Entity source graph changed before publication"))
            }
        }
        return PassResult(name, changes, refusals = refusals)
    }
}
