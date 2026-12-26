package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Source-bound 1.21.1 entity physical contracts whose 26.1.2 spellings or descriptors changed.
 *
 * Every candidate is classified against the 1.21.1 symbol graph before any action is returned. Declaration/body/call and
 * receiver nodes are retained whenever the target Java shape permits it. Field-to-getter and accessor-cast rewrites run
 * late, after other planners have acted on the source nodes. Ambiguous calls, method references, writes, mixin targets,
 * or project-owned target-name collisions fail closed.
 *
 * The empty `checkInsideBlocks` transport is pinned to `net/minecraft/world/entity/Entity.java`: the 1.21.1 source
 * (sha256 8e4d7b36eeea5de997d064ae7f9863d22b702eb650fd7eb22982ebdf76907839) has no `isAffectedByBlocks` hook, while
 * the 26.1.2 source (sha256 f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd) gates both block-effect paths through
 * `isAffectedByBlocks() = !isRemoved() && !noPhysics`. An exact scan of the pinned 26.1.2 entity sources found native
 * declarations only in Entity, Vex, and ShulkerBullet; the latter two return `!isRemoved()` and therefore make
 * `noPhysics=true` insufficient. Project declarations are checked directly, those two native ancestors are refused,
 * and non-Minecraft dependency superclasses fail closed instead of asking the old graph for a target-only method.
 */
internal class Neo2612EntityPhysicalContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private data class ExperiencePlan(
        val method: MethodDeclaration,
        val levelName: String,
        val superCalls: MutableList<MethodCallExpr> = mutableListOf()
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> runCatching { declaration.resolve().qualifiedName }.getOrNull() }.toSet()
    private val used = linkedSetOf<String>()

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun addLate(unit: CompilationUnit, action: () -> Unit) {
        late.getOrPut(unit) { mutableListOf() } += action
    }

    init {
        planFluidHook()
        planExperienceSignatures()
        planWaterAirSupply()
        planCollisionSignatures()
        planNoPhysicsEmptyChecks()
        planInsideBlockEffects()
        planSyncField()
        planArrowState()
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    fun notes(): List<ReportNote> = used.map { contract ->
        ReportNote("Entity physical contracts", contract)
    }

    private fun planFluidHook() {
        val declarations = mutableListOf<MethodDeclaration>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != OLD_FLUID || method.parameters.isNotEmpty() || method.isStatic) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin $OLD_FLUID declarations target native code and cannot be renamed as project entity overrides: ${method.declarationAsString}"
            }
            val resolved = resolve(method, "fluid hook")
            if (resolved.returnType.describe() != "boolean" || !isA(resolved.declaringType(), ENTITY)) continue
            require(inheritedMethods(resolved.declaringType(), OLD_FLUID, emptyList(), "boolean").any {
                it.declaringType().qualifiedName == ENTITY
            }) { "Cannot prove ${resolved.qualifiedSignature} overrides 1.21.1 Entity#$OLD_FLUID" }
            val collision = sourceMethods(resolved.declaringType(), NEW_FLUID, emptyList()).filter { it.qualifiedSignature != resolved.qualifiedSignature }
            require(collision.isEmpty()) {
                "${resolved.declaringType().qualifiedName} already has project $NEW_FLUID(); renaming $OLD_FLUID would collide: ${collision.joinToString { it.qualifiedSignature }}"
            }
            declarations += method
        }
        val migrated = declarations.map { resolve(it, "fluid hook declaration").qualifiedSignature }.toSet()

        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == OLD_FLUID && it.arguments.isEmpty() }) {
                val resolved = resolve(call, "fluid hook call")
                if (parameters(resolved).isEmpty() && resolved.returnType.describe() == "boolean" &&
                    (resolved.declaringType().qualifiedName == ENTITY || resolved.qualifiedSignature in migrated)) {
                    require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                        "Mixin $OLD_FLUID call cannot be rewritten automatically: $call"
                    }
                    add(unit) { call.setName(NEW_FLUID) }
                    used += "Renamed source Entity#$OLD_FLUID() call to 26.1.2 `$NEW_FLUID()`."
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == OLD_FLUID }) {
                val resolved = resolve(reference, "fluid hook reference")
                if (parameters(resolved).isEmpty() &&
                    (resolved.declaringType().qualifiedName == ENTITY || resolved.qualifiedSignature in migrated)) {
                    throw IllegalArgumentException("A source reference to migrated 1.21.1 Entity#$OLD_FLUID has no proven 26.1.2 target: $reference")
                }
            }
        }

        for (method in declarations) {
            add(method.findCompilationUnit().orElseThrow()) { method.setName(NEW_FLUID) }
            used += "Renamed the source-bound Entity fluid override `$OLD_FLUID()` to 26.1.2 `$NEW_FLUID()` without replacing its body."
        }
    }

    private fun planExperienceSignatures() {
        val plans = mutableListOf<ExperiencePlan>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != EXPERIENCE || method.parameters.isNotEmpty() || method.isStatic) continue
            val resolved = resolve(method, "experience declaration")
            if (resolved.returnType.describe() != "int" || !isA(resolved.declaringType(), LIVING_ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin $EXPERIENCE declarations cannot be threaded with a project ServerLevel parameter: ${method.declarationAsString}"
            }
            require(inheritedMethods(resolved.declaringType(), EXPERIENCE, emptyList(), "int").any {
                isA(it.declaringType(), LIVING_ENTITY)
            }) { "Cannot prove ${resolved.qualifiedSignature} overrides a 1.21.1 LivingEntity experience hook" }
            val collision = sourceMethods(resolved.declaringType(), EXPERIENCE, listOf(SERVER_LEVEL))
            require(collision.isEmpty()) {
                "${resolved.declaringType().qualifiedName} already has project $EXPERIENCE($SERVER_LEVEL); adding the target descriptor would collide: " +
                    collision.joinToString { it.qualifiedSignature }
            }
            plans += ExperiencePlan(method, freshName(method, "serverLevel"))
        }

        val byMethod = IdentityHashMap<MethodDeclaration, ExperiencePlan>().apply { plans.forEach { put(it.method, it) } }
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == EXPERIENCE && it.arguments.isEmpty() }) {
                val target = resolve(call, "experience call")
                if (!legacyExperience(target)) continue
                val owner = call.findAncestor(MethodDeclaration::class.java).orElseThrow {
                    IllegalArgumentException("A 1.21.1 $EXPERIENCE call outside a method has no captured 26.1.2 ServerLevel: $call")
                }
                val plan = byMethod[owner]
                if (plan != null && owned(call, owner) && call.scope.orElse(null) is SuperExpr) {
                    plan.superCalls += call
                    continue
                }
                val levelArg = if (owned(call, owner)) provenExperienceLevelArg(call, owner) else null
                if (levelArg != null) {
                    add(unit) { call.addArgument(levelArg) }
                    used += "Threaded proven enclosing ServerLevel into source `$EXPERIENCE()` call."
                    continue
                }
                throw IllegalArgumentException(
                    "A zero-argument 1.21.1 $EXPERIENCE call can only be threaded from super inside its migrated override: $call"
                )
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == EXPERIENCE }) {
                if (legacyExperience(resolve(reference, "experience method reference"))) {
                    throw IllegalArgumentException("A 1.21.1 $EXPERIENCE method reference has no captured 26.1.2 ServerLevel: $reference")
                }
            }
        }

        for (plan in plans) {
            add(plan.method.findCompilationUnit().orElseThrow()) {
                plan.method.addParameter(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), plan.levelName))
                plan.superCalls.forEach { it.addArgument(NameExpr(plan.levelName)) }
            }
            used += "Added the collision-safe fully-qualified 26.1.2 ServerLevel parameter to source `$EXPERIENCE` overrides and threaded exact super calls through the retained call nodes."
        }
    }

    private fun planWaterAirSupply() {
        val originalParameters = listOf("int")
        fun sourceHook(method: ResolvedMethodDeclaration): Boolean =
            method.name == AIR_SUPPLY && parameters(method) == originalParameters &&
                method.returnType.isVoid && isA(method.declaringType(), WATER_ANIMAL)

        val levels = IdentityHashMap<MethodDeclaration, String>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != AIR_SUPPLY || method.isStatic ||
                method.parameters.map { it.typeAsString } != originalParameters) continue
            val resolved = resolve(method, "air supply override")
            if (!sourceHook(resolved)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit) &&
                inheritedMethods(resolved.declaringType(), AIR_SUPPLY, originalParameters, "void")
                    .any { it.declaringType().qualifiedName == WATER_ANIMAL }) {
                "Cannot bind the project override to 1.21.1 WaterAnimal#$AIR_SUPPLY: ${method.declarationAsString}"
            }
            require(sourceMethods(resolved.declaringType(), AIR_SUPPLY, listOf(SERVER_LEVEL, "int")).isEmpty()) {
                "Project method would collide with the target WaterAnimal#$AIR_SUPPLY descriptor: ${method.declarationAsString}"
            }
            val level = freshName(method, "serverLevel")
            levels[method] = level
            add(unit) { method.parameters.add(0, Parameter(StaticJavaParser.parseType(SERVER_LEVEL), level)) }
            used += "Retained the source WaterAnimal air supply override on the 26.1.2 server callback, which receives its ServerLevel from baseTick."
        }
        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == AIR_SUPPLY }) {
                require(!sourceHook(resolve(reference, "air supply method reference"))) {
                    "Air supply method reference needs a captured ServerLevel: $reference"
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == AIR_SUPPLY && it.arguments.size == 1 }) {
                if (!sourceHook(resolve(call, "air supply call"))) continue
                val owner = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val scope = call.scope.orElse(null)
                val level = levels[owner]
                require(owner != null && level != null && owned(call, owner) && scope is SuperExpr && scope.typeName.isEmpty) {
                    "Air supply call needs the ServerLevel of its migrated override: $call"
                }
                add(unit) { call.arguments.add(0, NameExpr(level)) }
            }
        }
    }

    private fun provenExperienceLevelArg(call: MethodCallExpr, owner: MethodDeclaration): Expression? {
        val scope = call.scope.orElse(null)
        if (scope != null && scope !is ThisExpr && scope !is NameExpr) return null
        fun matchesReceiverLevel(expr: Expression): Boolean {
            if (expr !is MethodCallExpr || expr.nameAsString != "level" || expr.arguments.isNotEmpty()) return false
            val levelScope = expr.scope.orElse(null)
            return when (scope) {
                null, is ThisExpr -> levelScope == null || levelScope is ThisExpr
                is NameExpr -> (levelScope as? NameExpr)?.nameAsString == scope.nameAsString
                else -> false
            }
        }
        fun conjuncts(expr: Expression): List<Expression> = when {
            expr is EnclosedExpr -> conjuncts(expr.inner)
            expr is BinaryExpr && expr.operator == BinaryExpr.Operator.AND -> conjuncts(expr.left) + conjuncts(expr.right)
            else -> listOf(expr)
        }
        fun extractServerLevel(cond: Expression): Expression? {
            for (c in conjuncts(cond)) {
                val check = (c as? EnclosedExpr)?.inner ?: c
                if (check !is com.github.javaparser.ast.expr.InstanceOfExpr) continue
                val resolvedType = runCatching { check.type.resolve().describe() }.getOrNull() ?: continue
                if (resolvedType != SERVER_LEVEL) continue
                if (!matchesReceiverLevel(check.expression)) continue
                val pattern = check.pattern.orElse(null) as? com.github.javaparser.ast.expr.TypePatternExpr
                if (pattern != null) return NameExpr(pattern.nameAsString)
                return com.github.javaparser.ast.expr.CastExpr(StaticJavaParser.parseType(SERVER_LEVEL), check.expression.clone())
            }
            return null
        }
        var current: Node? = call
        while (current != null && current !== owner) {
            val parent = current.parentNode.orElse(null) ?: break
            if (parent is com.github.javaparser.ast.stmt.IfStmt && parent.thenStmt === current) {
                extractServerLevel(parent.condition)?.let { return it }
            }
            if (parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && parent.right === current) {
                extractServerLevel(parent.left)?.let { return it }
            }
            current = parent
        }
        if (scope == null || scope is ThisExpr) {
            val params = owner.parameters.filter { runCatching { it.type.resolve().describe() }.getOrNull() == SERVER_LEVEL }
            if (params.size == 1) {
                val pName = params.single().nameAsString
                val assigned = owner.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == pName }
                if (!assigned) return NameExpr(pName)
            }
        }
        return null
    }

    private fun planCollisionSignatures() {
        val declarations = mutableListOf<Pair<MethodDeclaration, String>>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != COLLISION || method.parameters.isNotEmpty() || method.isStatic) continue
            val resolved = resolve(method, "collision declaration")
            if (resolved.returnType.describe() != "boolean" || !isA(resolved.declaringType(), ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin $COLLISION declarations cannot be rewritten as project entity overrides: ${method.declarationAsString}"
            }
            require(inheritedMethods(resolved.declaringType(), COLLISION, emptyList(), "boolean").any {
                it.declaringType().qualifiedName == ENTITY
            }) { "Cannot prove ${resolved.qualifiedSignature} overrides 1.21.1 Entity#$COLLISION" }
            val collision = sourceMethods(resolved.declaringType(), COLLISION, listOf(ENTITY))
            require(collision.isEmpty()) {
                "${resolved.declaringType().qualifiedName} already has project $COLLISION($ENTITY); adding the target descriptor would collide: " +
                    collision.joinToString { it.qualifiedSignature }
            }
            declarations += method to freshName(method, "other")
        }
        val migrated = declarations.map { (method, _) -> resolve(method, "collision declaration").qualifiedSignature }.toSet()
        val declarationParamByMethod = IdentityHashMap<MethodDeclaration, String>()
        declarations.forEach { (method, name) -> declarationParamByMethod[method] = name }

        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == COLLISION && it.arguments.isEmpty() }) {
                val target = resolve(call, "collision call")
                if (parameters(target).isEmpty() &&
                    (target.declaringType().qualifiedName == ENTITY || target.qualifiedSignature in migrated)) {
                    val counterpartArg = collisionCounterpartArgument(call, declarationParamByMethod)
                    if (counterpartArg != null) {
                        add(unit) { call.addArgument(counterpartArg) }
                        used += if (counterpartArg is NullLiteralExpr) {
                            "Passed `null` to single-entity `$COLLISION(@Nullable Entity)` query matching 26.1.2 `EntitySelector.CAN_BE_COLLIDED_WITH`."
                        } else {
                            "Passed the proven collision counterpart to the new `$COLLISION(Entity)` signature."
                        }
                    } else {
                        throw IllegalArgumentException("A zero-argument migrated 1.21.1 Entity#$COLLISION call has no proven 26.1.2 other entity: $call")
                    }
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == COLLISION }) {
                val target = resolve(reference, "collision method reference")
                if (parameters(target).isEmpty() &&
                    (target.declaringType().qualifiedName == ENTITY || target.qualifiedSignature in migrated)) {
                    throw IllegalArgumentException("A migrated 1.21.1 Entity#$COLLISION method reference has no bound 26.1.2 Entity argument: $reference")
                }
            }
        }

        for ((method, name) in declarations) {
            add(method.findCompilationUnit().orElseThrow()) {
                method.addParameter(Parameter(StaticJavaParser.parseType(ENTITY), name))
            }
            used += "Added the 26.1.2 `Entity` argument to exact source-bound `$COLLISION()` overrides without replacing their bodies."
        }
    }

    /**
     * Mojang's `canVehicleCollide(Entity vehicle, Entity entity)` pattern checks
     * `(entity.canBeCollidedWith() || entity.isPushable()) && !vehicle.isPassengerOfSameVehicle(entity)`.
     * In 26.1.2 `Entity#canBeCollidedWith(@Nullable Entity)` receives the other colliding vehicle/entity.
     */
    private fun vehicleCollisionOtherEntity(call: MethodCallExpr): String? {
        val receiverName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (!owned(call, enclosing) || enclosing.parameters.size != 2) return null
        val entityParams = enclosing.parameters.all { param ->
            runCatching {
                val resolved = param.type.resolve()
                resolved.isReferenceType && isA(resolved.asReferenceType().typeDeclaration.orElse(null), ENTITY)
            }.getOrDefault(false)
        }
        if (!entityParams) return null
        val names = enclosing.parameters.map { it.nameAsString }
        val receiverIdx = names.indexOf(receiverName).takeIf { it >= 0 } ?: return null
        val otherParam = names[1 - receiverIdx]
        if (otherParam == receiverName) return null
        if (enclosing.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString in names }) return null
        if (enclosing.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in names }) return null
        val sameVehicleCheck = enclosing.findAll(MethodCallExpr::class.java).any { check ->
            check.nameAsString == "isPassengerOfSameVehicle" && check.arguments.size == 1 &&
                run {
                    val sName = (check.scope.orElse(null) as? NameExpr)?.nameAsString
                    val aName = (check.getArgument(0) as? NameExpr)?.nameAsString
                    (sName == receiverName && aName == otherParam) || (sName == otherParam && aName == receiverName)
                }
        }
        return if (sameVehicleCheck) otherParam else null
    }

    private fun entityCollisionPeer(call: MethodCallExpr): String? {
        val scope = call.scope.orElse(null)
        if (scope != null && !(scope is ThisExpr && scope.typeName.isEmpty) &&
            !(scope is SuperExpr && scope.typeName.isEmpty)) return null
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (enclosing.nameAsString != "canCollideWith" || enclosing.isStatic || !owned(call, enclosing)) return null
        val peer = enclosing.parameters.singleOrNull()?.nameAsString ?: return null
        val override = resolve(enclosing, "entity collision counterpart")
        if (parameters(override) != listOf(ENTITY) || override.returnType.describe() != "boolean" ||
            inheritedMethods(override.declaringType(), "canCollideWith", listOf(ENTITY), "boolean")
                .none { it.declaringType().qualifiedName == ENTITY }) return null
        if (enclosing.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == peer }) return null
        return peer
    }

    private fun collisionCounterpartArgument(
        call: MethodCallExpr,
        declarationParamByMethod: Map<MethodDeclaration, String>
    ): Expression? {
        val scope = call.scope.orElse(null)
        val isSelfScope = scope == null || (scope is ThisExpr && scope.typeName.isEmpty) ||
            (scope is SuperExpr && scope.typeName.isEmpty)
        if (isSelfScope) {
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enclosing != null && owned(call, enclosing)) {
                declarationParamByMethod[enclosing]?.let { return NameExpr(it) }
            }
            entityCollisionPeer(call)?.let { return NameExpr(it) }
        } else {
            vehicleCollisionOtherEntity(call)?.let { return NameExpr(it) }
            if (isPeerCollisionSelfCall(call)) return ThisExpr()
        }
        return if (isSingleEntityCollisionQuery(call, isSelfScope)) NullLiteralExpr() else null
    }

    /**
     * Mojang's `Entity#canCollideWith(Entity entity)` checks `entity.canBeCollidedWith(this)` (26.1.2 Entity.java:2300).
     */
    private fun isPeerCollisionSelfCall(call: MethodCallExpr): Boolean {
        val receiverName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (enclosing.nameAsString != "canCollideWith" || enclosing.isStatic || !owned(call, enclosing)) return false
        val peer = enclosing.parameters.singleOrNull()?.nameAsString ?: return false
        if (peer != receiverName) return false
        val override = resolve(enclosing, "entity collision counterpart")
        if (parameters(override) != listOf(ENTITY) || override.returnType.describe() != "boolean" ||
            inheritedMethods(override.declaringType(), "canCollideWith", listOf(ENTITY), "boolean")
                .none { it.declaringType().qualifiedName == ENTITY }) return false
        return enclosing.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == peer }
    }

    /**
     * In 26.1.2, `Entity#canBeCollidedWith(@Nullable Entity other)` accepts `null` when no colliding entity exists,
     * as in Mojang's `EntitySelector.CAN_BE_COLLIDED_WITH = NO_SPECTATORS.and(entity -> entity.canBeCollidedWith(null))`
     * (EntitySelector.java:18). Fail closed whenever another Entity-typed candidate (or unresolvable binding) is in scope.
     */
    private fun isSingleEntityCollisionQuery(call: MethodCallExpr, isSelfScope: Boolean): Boolean {
        val receiverName = if (isSelfScope) null else (call.scope.orElse(null) as? NameExpr)?.nameAsString
        val enclosingType = call.findAncestor(TypeDeclaration::class.java).orElse(null)
        val enclosingTypeIsEntity = enclosingType != null && runCatching {
            val resolved = enclosingType.resolve()
            resolved is ResolvedReferenceTypeDeclaration && isA(resolved, ENTITY)
        }.getOrDefault(true)

        val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
        val enclosingCtor = call.findAncestor(ConstructorDeclaration::class.java).orElse(null)
        val callableIsStatic = enclosingMethod?.isStatic ?: (enclosingCtor == null)
        if (!isSelfScope && !callableIsStatic && enclosingTypeIsEntity) return false

        fun maybeEntityType(node: Node, type: com.github.javaparser.ast.type.Type): Boolean {
            if (type.isUnknownType) {
                val parent = node.parentNode.orElse(null)
                if (parent is LambdaExpr && node is Parameter) {
                    val resolved = runCatching { node.resolve().type }.getOrNull() ?: return true
                    return !resolved.isPrimitive && (
                        !resolved.isReferenceType ||
                            resolved.asReferenceType().typeDeclaration.map { isA(it, ENTITY) }.orElse(true)
                        )
                }
                return true
            }
            if (type.isVarType && node is VariableDeclarator) {
                val init = node.initializer.orElse(null) ?: return true
                val resolved = runCatching { init.calculateResolvedType() }.getOrNull() ?: return true
                return !resolved.isPrimitive && (
                    !resolved.isReferenceType ||
                        resolved.asReferenceType().typeDeclaration.map { isA(it, ENTITY) }.orElse(true)
                    )
            }
            val resolved = runCatching { type.resolve() }.getOrNull() ?: return true
            if (resolved.isPrimitive) return false
            if (!resolved.isReferenceType) return true
            return resolved.asReferenceType().typeDeclaration.map { isA(it, ENTITY) }.orElse(true)
        }

        var current: Node? = call.parentNode.orElse(null)
        while (current != null && current !== enclosingType) {
            when (current) {
                is LambdaExpr -> {
                    for (param in current.parameters) {
                        if (param.nameAsString != receiverName && maybeEntityType(param, param.type)) return false
                    }
                }
                is MethodDeclaration -> {
                    for (param in current.parameters) {
                        if (param.nameAsString != receiverName && maybeEntityType(param, param.type)) return false
                    }
                }
                is ConstructorDeclaration -> {
                    for (param in current.parameters) {
                        if (param.nameAsString != receiverName && maybeEntityType(param, param.type)) return false
                    }
                }
            }
            current = current.parentNode.orElse(null)
        }

        val scopeOwner: Node? = enclosingMethod ?: enclosingCtor
        if (scopeOwner != null) {
            for (local in scopeOwner.findAll(VariableDeclarator::class.java)) {
                if (local.nameAsString != receiverName && maybeEntityType(local, local.type)) return false
            }
        }
        return true
    }

    private fun planNoPhysicsEmptyChecks() {
        val candidates = mutableListOf<Pair<MethodDeclaration, ClassOrInterfaceDeclaration>>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != INSIDE_BLOCKS || method.parameters.isNotEmpty() || method.isStatic) continue
            val resolved = resolve(method, "inside-block declaration")
            if (resolved.returnType.describe() != "void" || !isA(resolved.declaringType(), ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin $INSIDE_BLOCKS declarations cannot use the project noPhysics proof: ${method.declarationAsString}"
            }
            require(inheritedMethods(resolved.declaringType(), INSIDE_BLOCKS, emptyList(), "void").any {
                it.declaringType().qualifiedName == ENTITY
            }) { "Cannot prove ${resolved.qualifiedSignature} overrides 1.21.1 Entity#$INSIDE_BLOCKS" }
            val body = method.body.orElseThrow { IllegalArgumentException("$INSIDE_BLOCKS override has no source body: ${method.declarationAsString}") }
            if (body.statements.isNotEmpty()) continue
            require(method.allContainedComments.isEmpty() && !method.comment.isPresent) {
                "$INSIDE_BLOCKS removal is limited to a comment-free empty source override: ${method.declarationAsString}"
            }
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            require(owner.resolve().qualifiedName == resolved.declaringType().qualifiedName) {
                "Nested $INSIDE_BLOCKS declaration has no direct class owner: ${method.declarationAsString}"
            }
            candidates += method to owner
        }
        if (candidates.isEmpty()) return
        val migrated = candidates.map { (method, _) -> resolve(method, "inside-block declaration").qualifiedSignature }.toSet()
        val candidateTypes = candidates.map { (_, owner) -> owner.resolve() }

        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == INSIDE_BLOCKS && it.arguments.isEmpty() }) {
                val target = resolve(call, "inside-block call")
                if (parameters(target).isNotEmpty()) continue
                val receiverType = call.scope.orElse(null)
                    ?.let { runCatching { it.calculateResolvedType() }.getOrNull()?.takeIf { t -> t.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null) }
                    ?: call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { runCatching { it.resolve() }.getOrNull() }
                val touchesMigrated = target.qualifiedSignature in migrated ||
                    target.declaringType().qualifiedName == ENTITY && (receiverType == null || candidateTypes.any { cand ->
                        cand.qualifiedName == receiverType.qualifiedName || isA(cand, receiverType.qualifiedName) || isA(receiverType, cand.qualifiedName)
                    })
                if (touchesMigrated) {
                    throw IllegalArgumentException("A source call to removed 1.21.1 Entity#$INSIDE_BLOCKS prevents narrow noPhysics transport: $call")
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == INSIDE_BLOCKS }) {
                val target = resolve(reference, "inside-block method reference")
                if (parameters(target).isEmpty() &&
                    (target.declaringType().qualifiedName == ENTITY || target.qualifiedSignature in migrated)) {
                    throw IllegalArgumentException("A source reference to removed 1.21.1 Entity#$INSIDE_BLOCKS prevents narrow noPhysics transport: $reference")
                }
            }
        }

        val assignments = units.flatMap { it.findAll(AssignExpr::class.java) }.filter { isField(it.target, ENTITY, NO_PHYSICS) }
        val updates = units.flatMap { it.findAll(UnaryExpr::class.java) }.filter {
            it.operator in setOf(UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.PREFIX_INCREMENT) && isField(it.expression, ENTITY, NO_PHYSICS)
        }
        for ((method, owner) in candidates) {
            val resolvedOwner = owner.resolve()
            val superclassChain = superclassChain(resolvedOwner)
            val projectAncestors = superclassChain.map { it.qualifiedName }.filter { it in sourceTypes }
            require(projectAncestors.isEmpty()) {
                "Empty $INSIDE_BLOCKS removal is limited to a class with no project superclass contract: ${resolvedOwner.qualifiedName} inherits ${projectAncestors.joinToString()}"
            }
            val nativeGateAncestors = superclassChain.map { it.qualifiedName }.filter { it in TARGET_NATIVE_GATE_OVERRIDES }
            require(nativeGateAncestors.isEmpty()) {
                "Empty $INSIDE_BLOCKS removal cannot cross a target-native $AFFECTED_BY_BLOCKS override that ignores noPhysics: " +
                    "${resolvedOwner.qualifiedName} inherits ${nativeGateAncestors.joinToString()}"
            }
            val unprovenDependencyAncestors = superclassChain.map { it.qualifiedName }.filter { ancestor ->
                ancestor !in sourceTypes && ancestor != ENTITY && ancestor != JAVA_OBJECT && ancestor != NEOFORGE_ATTACHMENT_HOLDER &&
                    !ancestor.startsWith(MINECRAFT_ENTITY_PREFIX)
            }
            require(unprovenDependencyAncestors.isEmpty()) {
                "Empty $INSIDE_BLOCKS removal cannot prove the 26.1.2 block-effect gate through a non-Minecraft dependency superclass: " +
                    "${resolvedOwner.qualifiedName} inherits ${unprovenDependencyAncestors.joinToString()}"
            }
            val gateCollisions = projectHierarchyMethods(resolvedOwner, AFFECTED_BY_BLOCKS, emptyList())
            require(gateCollisions.isEmpty()) {
                "${resolvedOwner.qualifiedName} or a project descendant has a project $AFFECTED_BY_BLOCKS hook, so noPhysics does not prove the 26.1.2 block-effect gate: " +
                    gateCollisions.joinToString { it.qualifiedSignature }
            }
            val constructors = owner.constructors
            require(constructors.isNotEmpty()) { "${resolvedOwner.qualifiedName} has no explicit constructor proving noPhysics=true" }
            val allowed = linkedSetOf<AssignExpr>()
            for (constructor in constructors) {
                val direct = constructor.body.statements.mapNotNull { statement ->
                    val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr ?: return@mapNotNull null
                    assignment.takeIf {
                        isField(it.target, ENTITY, NO_PHYSICS) && isThisField(it.target) &&
                            it.operator == AssignExpr.Operator.ASSIGN && (it.value as? BooleanLiteralExpr)?.value == true
                    }
                }
                require(direct.size == 1) {
                    "Every ${resolvedOwner.qualifiedName} constructor must directly establish noPhysics=true exactly once: ${constructor.declarationAsString}"
                }
                allowed += direct.single()
            }
            val unsafeAssignments = assignments.filter { assignment ->
                if (assignment in allowed) return@filter false
                val enclosing = enclosingType(assignment)?.let { runCatching { it.resolve() }.getOrNull() }
                val affectsOwner = enclosing != null && isA(enclosing, resolvedOwner.qualifiedName)
                affectsOwner || !isThisField(assignment.target)
            }
            val unsafeUpdates = updates.filter { update ->
                val enclosing = enclosingType(update)?.let { runCatching { it.resolve() }.getOrNull() }
                val affectsOwner = enclosing != null && isA(enclosing, resolvedOwner.qualifiedName)
                affectsOwner || !isThisField(update.expression)
            }
            require(unsafeAssignments.isEmpty() && unsafeUpdates.isEmpty()) {
                "Cannot prove ${resolvedOwner.qualifiedName} keeps noPhysics=true; unsafe writes: " +
                    (unsafeAssignments.map { it.toString() } + unsafeUpdates.map { it.toString() }).joinToString()
            }
            addLate(method.findCompilationUnit().orElseThrow()) {
                require(method.remove()) { "Failed to remove proven empty $INSIDE_BLOCKS override from ${resolvedOwner.qualifiedName}" }
            }
            used += "Removed an empty 1.21.1 `$INSIDE_BLOCKS()` override only after every constructor established `noPhysics=true`, all writes and calls were covered, and no project, target-native, or unproven dependency superclass changed the 26.1.2 block gate. " +
                "Source `$TARGET_ENTITY_SOURCE` sha256 `$SOURCE_ENTITY_SHA256` has no target gate; target sha256 `$TARGET_ENTITY_SHA256` applies both block-effect paths through `isAffectedByBlocks() = !isRemoved() && !noPhysics`. " +
                "Pinned `$TARGET_ENTITY_SOURCES_JAR` sha256 `$TARGET_ENTITY_SOURCES_JAR_SHA256` declares that hook under `net/minecraft/world/entity` only in Entity, `$TARGET_VEX_SOURCE` sha256 `$TARGET_VEX_SHA256`, and `$TARGET_SHULKER_BULLET_SOURCE` sha256 `$TARGET_SHULKER_BULLET_SHA256`; the two overrides return `!isRemoved()` and ignore noPhysics."
        }
    }

    private fun planInsideBlockEffects() {
        val nonEmptyDeclarations = mutableListOf<MethodDeclaration>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != INSIDE_BLOCKS || method.parameters.isNotEmpty() || method.isStatic) continue
            val body = method.body.orElse(null) ?: continue
            if (body.statements.isEmpty()) continue
            val resolved = resolve(method, "inside-block declaration")
            if (resolved.returnType.describe() != "void" || !isA(resolved.declaringType(), ENTITY)) continue
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin $INSIDE_BLOCKS declarations cannot be renamed as project entity overrides: ${method.declarationAsString}"
            }
            require(inheritedMethods(resolved.declaringType(), INSIDE_BLOCKS, emptyList(), "void").any {
                it.declaringType().qualifiedName == ENTITY
            }) { "Cannot prove ${resolved.qualifiedSignature} overrides 1.21.1 Entity#$INSIDE_BLOCKS" }
            val collision = sourceMethods(resolved.declaringType(), APPLY_BLOCK_EFFECTS, emptyList()) +
                projectHierarchyMethods(resolved.declaringType(), APPLY_BLOCK_EFFECTS, emptyList())
            require(collision.isEmpty()) {
                "${resolved.declaringType().qualifiedName} hierarchy already has project $APPLY_BLOCK_EFFECTS(); renaming $INSIDE_BLOCKS would collide: " +
                    collision.joinToString { it.qualifiedSignature }
            }
            if (isA(resolved.declaringType(), ABSTRACT_MINECART_1211) || isA(resolved.declaringType(), ABSTRACT_MINECART_2612)) {
                require(method.isPublic) {
                    "AbstractMinecart#$APPLY_BLOCK_EFFECTS is public in 26.1.2; overriding $INSIDE_BLOCKS must be public: ${method.declarationAsString}"
                }
            }
            nonEmptyDeclarations += method
        }
        val nonEmptySignatures = nonEmptyDeclarations.map { resolve(it, "inside-block declaration").qualifiedSignature }.toSet()

        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == INSIDE_BLOCKS && it.arguments.isEmpty() }) {
                val target = resolve(call, "inside-block call")
                if (parameters(target).isEmpty() && target.returnType.describe() == "void" &&
                    (target.declaringType().qualifiedName == ENTITY || target.qualifiedSignature in nonEmptySignatures)) {
                    require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                        "Mixin $INSIDE_BLOCKS call cannot be rewritten automatically: $call"
                    }
                    add(unit) { call.setName(APPLY_BLOCK_EFFECTS) }
                    used += "Renamed source Entity#$INSIDE_BLOCKS() call to 26.1.2 `$APPLY_BLOCK_EFFECTS()`."
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == INSIDE_BLOCKS }) {
                val target = resolve(reference, "inside-block method reference")
                if (parameters(target).isEmpty() && target.returnType.describe() == "void" &&
                    (target.declaringType().qualifiedName == ENTITY || target.qualifiedSignature in nonEmptySignatures)) {
                    throw IllegalArgumentException("A source reference to 1.21.1 Entity#$INSIDE_BLOCKS has no proven 26.1.2 target: $reference")
                }
            }
        }

        for (method in nonEmptyDeclarations) {
            add(method.findCompilationUnit().orElseThrow()) { method.setName(APPLY_BLOCK_EFFECTS) }
            used += "Renamed non-empty 1.21.1 Entity#$INSIDE_BLOCKS() override to 26.1.2 `$APPLY_BLOCK_EFFECTS()`."
        }
    }

    private fun planSyncField() {
        val accesses = mutableListOf<Node>()
        for (unit in units) {
            for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == OLD_SYNC }) {
                val field = resolve(access, "sync field")
                if (exactField(field, ENTITY, OLD_SYNC)) accesses += access
            }
            for (access in unit.findAll(NameExpr::class.java).filter { it.nameAsString == OLD_SYNC }) {
                val field = resolve(access, "sync field")
                if (exactField(field, ENTITY, OLD_SYNC)) accesses += access
            }
        }
        for (access in accesses) {
            val unit = access.findCompilationUnit().orElseThrow()
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin access to Entity#$OLD_SYNC cannot be renamed as a project source field: $access"
            }
            add(unit) {
                when (access) {
                    is FieldAccessExpr -> access.setName(NEW_SYNC)
                    is NameExpr -> access.setName(NEW_SYNC)
                    else -> error("Unexpected sync field node $access")
                }
            }
            used += "Renamed only symbol-resolved 1.21.1 `Entity#$OLD_SYNC` reads and writes to 26.1.2 `Entity#$NEW_SYNC`, retaining each access and receiver node."
        }
    }

    private fun planArrowState() {
        val inGroundReads = mutableListOf<Expression>()
        val baseDamageCalls = mutableListOf<MethodCallExpr>()
        val inGroundCollisions = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { method ->
            if (method.nameAsString != IN_GROUND_GETTER || method.parameters.isNotEmpty() || method.isStatic) false else {
                val resolved = resolve(method, "arrow in-ground target collision")
                resolved.returnType.describe() == "boolean" && isA(resolved.declaringType(), OLD_ARROW)
            }
        }
        require(inGroundCollisions.isEmpty()) {
            "Project AbstractArrow subtype already declares $IN_GROUND_GETTER(); field-read transport would change virtual dispatch: " +
                inGroundCollisions.joinToString { it.declarationAsString }
        }
        val damageOverrides = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { method ->
            if (method.nameAsString != BASE_DAMAGE || method.parameters.isNotEmpty() || method.isStatic) false else {
                val resolved = resolve(method, "arrow base-damage override")
                resolved.returnType.describe() == "double" && isA(resolved.declaringType(), OLD_ARROW)
            }
        }
        require(damageOverrides.isEmpty()) {
            "Project AbstractArrow subtype overrides $BASE_DAMAGE(); a private-field accessor would bypass source virtual dispatch: " +
                damageOverrides.joinToString { it.declarationAsString }
        }

        for (unit in units) {
            for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == IN_GROUND }) {
                val field = resolve(access, "arrow inGround field")
                if (!exactField(field, OLD_ARROW, IN_GROUND)) continue
                require(!writeContext(access)) { "1.21.1 AbstractArrow#$IN_GROUND writes need a separate setter transport: $access" }
                inGroundReads += access
            }
            for (access in unit.findAll(NameExpr::class.java).filter { it.nameAsString == IN_GROUND }) {
                val field = resolve(access, "arrow inGround field")
                if (!exactField(field, OLD_ARROW, IN_GROUND)) continue
                require(!writeContext(access)) { "1.21.1 AbstractArrow#$IN_GROUND writes need a separate setter transport: $access" }
                inGroundReads += access
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == BASE_DAMAGE && it.arguments.isEmpty() }) {
                val method = resolve(call, "arrow base damage call")
                if (method.declaringType().qualifiedName == OLD_ARROW && parameters(method).isEmpty() && method.returnType.describe() == "double") {
                    require(call.scope.orElse(null) !is SuperExpr) { "super.$BASE_DAMAGE() cannot be transported through an accessor cast: $call" }
                    baseDamageCalls += call
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == BASE_DAMAGE }) {
                val method = resolve(reference, "arrow base damage reference")
                if (method.declaringType().qualifiedName == OLD_ARROW && parameters(method).isEmpty() && method.returnType.describe() == "double") {
                    throw IllegalArgumentException("1.21.1 AbstractArrow#$BASE_DAMAGE method references need an explicit receiver accessor: $reference")
                }
            }
        }

        for (read in inGroundReads) {
            val unit = read.findCompilationUnit().orElseThrow()
            require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                "Mixin access to AbstractArrow#$IN_GROUND cannot be rewritten as a project getter call: $read"
            }
            addLate(unit) { replaceInGroundRead(read) }
            used += "Transported exact 1.21.1 `AbstractArrow#$IN_GROUND` reads to the 26.1.2 protected `$IN_GROUND_GETTER()` state getter; writes are refused."
        }

        if (baseDamageCalls.isNotEmpty()) {
            val modId = Neo2612Datagen().modId(project)
            val namespace = modId.replace(Regex("[^A-Za-z0-9_]"), "_")
            val methodName = "modporter\$$namespace\$baseDamage"
            val mixinName = "LegacyAbstractArrowBaseDamageAccessor"
            val accessor = mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = mixinName,
                source = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;

                    /** Reads the live persisted 26.1.2 arrow damage field used by the removed 1.21.1 getter. */
                    @Mixin(AbstractArrow.class)
                    public interface $mixinName {
                        @Accessor("baseDamage")
                        double $methodName();
                    }
                """.trimIndent() + "\n",
                target = TARGET_ARROW,
                targetSource = TARGET_ARROW_SOURCE,
                targetSourceSha256 = TARGET_ARROW_SHA256,
                family = "1.21.1 AbstractArrow live base damage getter"
            ))
            for (call in baseDamageCalls) {
                val unit = call.findCompilationUnit().orElseThrow()
                require(!Neo2612EntityRendering.isMixinUnit(unit)) {
                    "Mixin call to AbstractArrow#$BASE_DAMAGE cannot use a project-owned accessor: $call"
                }
                addLate(unit) { bindAccessor(call, accessor, methodName) }
            }
            used += "Rebound exact 1.21.1 `AbstractArrow#$BASE_DAMAGE()` calls to a per-mod, target-sha-bound accessor of the live 26.1.2 `baseDamage` field; no literal default is substituted."
        }
    }

    private fun replaceInGroundRead(read: Expression) {
        when (read) {
            is FieldAccessExpr -> {
                val receiver = read.scope
                read.setScope(NameExpr("modporterDetachedReceiver"))
                require(read.replace(MethodCallExpr(receiver, IN_GROUND_GETTER))) { "Failed to replace AbstractArrow#$IN_GROUND read: $read" }
            }
            is NameExpr -> require(read.replace(MethodCallExpr(IN_GROUND_GETTER))) {
                "Failed to replace implicit AbstractArrow#$IN_GROUND read: $read"
            }
            else -> error("Unexpected AbstractArrow#$IN_GROUND expression: $read")
        }
    }

    private fun bindAccessor(call: MethodCallExpr, accessor: String, methodName: String) {
        val receiver = call.scope.orElse(null) ?: ThisExpr()
        if (call.scope.isPresent) call.setScope(NameExpr("modporterDetachedReceiver"))
        val objectCast = CastExpr(StaticJavaParser.parseType("java.lang.Object"), receiver)
        val accessorCast = CastExpr(StaticJavaParser.parseType(accessor), EnclosedExpr(objectCast))
        call.setScope(EnclosedExpr(accessorCast))
        call.setName(methodName)
    }

    private fun sourceMethods(
        type: ResolvedReferenceTypeDeclaration,
        name: String,
        parameterTypes: List<String>
    ): List<ResolvedMethodDeclaration> = runCatching {
        type.allMethods.map { it.declaration }.filter { method ->
            method.declaringType().qualifiedName in sourceTypes && method.name == name && parameters(method) == parameterTypes
        }.distinctBy { it.qualifiedSignature }
    }.getOrElse { throw IllegalArgumentException("Cannot prove project $name methods for ${type.qualifiedName}: ${it.message}", it) }

    private fun superclassChain(root: ResolvedReferenceTypeDeclaration): List<ResolvedReferenceTypeDeclaration> {
        require(root.isClass) { "Cannot prove superclass chain for non-class ${root.qualifiedName}" }
        val chain = mutableListOf<ResolvedReferenceTypeDeclaration>()
        val seen = linkedSetOf(root.qualifiedName)
        var current = root
        while (true) {
            val parentType = try {
                current.asClass().superClass.orElse(null)
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot prove superclass of ${current.qualifiedName}: ${failure.message}", failure)
            } ?: break
            val parent = parentType.typeDeclaration.orElse(null)
                ?: throw IllegalArgumentException("Cannot resolve superclass ${parentType.describe()} of ${current.qualifiedName}")
            require(seen.add(parent.qualifiedName)) {
                "Cyclic superclass chain while proving ${root.qualifiedName}: ${parent.qualifiedName}"
            }
            chain += parent
            current = parent
        }
        return chain
    }

    private fun projectHierarchyMethods(
        root: ResolvedReferenceTypeDeclaration,
        name: String,
        parameterTypes: List<String>
    ): List<ResolvedMethodDeclaration> = runCatching {
        units.flatMap { it.findAll(MethodDeclaration::class.java) }
            .filter { it.nameAsString == name && it.parameters.size == parameterTypes.size }
            .map { resolve(it, "project $name collision") }
            .filter { method ->
                val declaring = method.declaringType()
                parameters(method) == parameterTypes && (declaring.qualifiedName == root.qualifiedName ||
                    declaring.allAncestors.any { it.qualifiedName == root.qualifiedName })
            }
            .distinctBy { it.qualifiedSignature }
    }.getOrElse { throw IllegalArgumentException("Cannot prove project $name hierarchy for ${root.qualifiedName}: ${it.message}", it) }

    private fun inheritedMethods(
        type: ResolvedReferenceTypeDeclaration,
        name: String,
        parameterTypes: List<String>,
        result: String
    ): List<ResolvedMethodDeclaration> = runCatching {
        type.allAncestors.flatMap { ancestor -> ancestor.typeDeclaration.orElse(null)?.declaredMethods.orEmpty() }.filter { method ->
            method.name == name && parameters(method) == parameterTypes && method.returnType.describe() == result
        }.distinctBy { it.qualifiedSignature }
    }.getOrElse { throw IllegalArgumentException("Cannot prove inherited $name for ${type.qualifiedName}: ${it.message}", it) }

    private fun legacyExperience(method: ResolvedMethodDeclaration): Boolean =
        method.name == EXPERIENCE && parameters(method).isEmpty() && method.returnType.describe() == "int" && isA(method.declaringType(), LIVING_ENTITY)

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }

    private fun exactField(value: ResolvedValueDeclaration, owner: String, name: String): Boolean =
        value.isField && value.name == name && value.asField().declaringType().qualifiedName == owner

    private fun isField(expression: Expression, owner: String, name: String): Boolean = when (expression) {
        is FieldAccessExpr -> expression.nameAsString == name && exactField(resolve(expression, "$owner#$name field"), owner, name)
        is NameExpr -> expression.nameAsString == name && exactField(resolve(expression, "$owner#$name field"), owner, name)
        else -> false
    }

    private fun isThisField(expression: Expression): Boolean = when (expression) {
        is NameExpr -> true
        is FieldAccessExpr -> expression.scope is ThisExpr
        else -> false
    }

    private fun writeContext(expression: Expression): Boolean {
        val parent = expression.parentNode.orElse(null)
        return parent is AssignExpr && parent.target === expression || parent is UnaryExpr && parent.expression === expression &&
            parent.operator in setOf(UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.PREFIX_INCREMENT)
    }

    private fun owned(node: Node, method: MethodDeclaration): Boolean {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null && current !== method) {
            if (current is MethodDeclaration || current is TypeDeclaration<*>) return false
            current = current.parentNode.orElse(null)
        }
        return current === method
    }

    private fun enclosingType(node: Node): ClassOrInterfaceDeclaration? =
        node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)

    private fun freshName(method: MethodDeclaration, base: String): String {
        val usedNames = method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
        if (base !in usedNames) return base
        var suffix = 2
        while ("$base$suffix" in usedNames) suffix++
        return "$base$suffix"
    }

    private fun resolve(method: MethodDeclaration, description: String): ResolvedMethodDeclaration = try {
        method.resolve()
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot resolve $description: ${method.declarationAsString}", failure)
    }

    private fun resolve(call: MethodCallExpr, description: String): ResolvedMethodDeclaration = try {
        Neo2612Resolution.method(call, types)
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot resolve $description: $call", failure)
    }

    private fun resolve(reference: MethodReferenceExpr, description: String): ResolvedMethodDeclaration = try {
        reference.resolve()
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot resolve $description: $reference", failure)
    }

    private fun resolve(access: FieldAccessExpr, description: String): ResolvedValueDeclaration = try {
        Neo2612Resolution.field(access, types)
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot resolve $description: $access", failure)
    }

    private fun resolve(access: NameExpr, description: String): ResolvedValueDeclaration = try {
        access.resolve()
    } catch (failure: Exception) {
        throw IllegalArgumentException("Cannot resolve $description: $access", failure)
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private companion object {
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        const val OLD_FLUID = "updateInWaterStateAndDoFluidPushing"
        const val NEW_FLUID = "updateFluidInteraction"
        const val EXPERIENCE = "getBaseExperienceReward"
        const val AIR_SUPPLY = "handleAirSupply"
        const val WATER_ANIMAL = "net.minecraft.world.entity.animal.WaterAnimal"
        const val COLLISION = "canBeCollidedWith"
        const val INSIDE_BLOCKS = "checkInsideBlocks"
        const val APPLY_BLOCK_EFFECTS = "applyEffectsFromBlocks"
        const val ABSTRACT_MINECART_1211 = "net.minecraft.world.entity.vehicle.AbstractMinecart"
        const val ABSTRACT_MINECART_2612 = "net.minecraft.world.entity.vehicle.minecart.AbstractMinecart"
        const val AFFECTED_BY_BLOCKS = "isAffectedByBlocks"
        const val NO_PHYSICS = "noPhysics"
        // Native NeoForge root below Entity; neither pinned SDK version declares the block-effect gate.
        // 21.1.230 source sha256 8a39c4a4cd669c60fc1a4666a4d4a4728af8724ad7aae48e1bafacb66bef1abe;
        // 26.1.2.126 source sha256 a979dff793e931c7347f71c01cfa6fed4051f22498a80e8c2de3a242ab78abb0.
        const val NEOFORGE_ATTACHMENT_HOLDER = "net.neoforged.neoforge.attachment.AttachmentHolder"
        const val TARGET_ENTITY_SOURCE = "net/minecraft/world/entity/Entity.java"
        const val SOURCE_ENTITY_SHA256 = "8e4d7b36eeea5de997d064ae7f9863d22b702eb650fd7eb22982ebdf76907839"
        const val TARGET_ENTITY_SHA256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd"
        const val TARGET_ENTITY_SOURCES_JAR = "minecraft-patched-26.1.2.126-sources.jar"
        const val TARGET_ENTITY_SOURCES_JAR_SHA256 = "63098392c95d86eba2dd9a3fc03030555f2c8e0ed11057d7b7659b24b5ff67a9"
        const val TARGET_VEX = "net.minecraft.world.entity.monster.Vex"
        const val TARGET_VEX_SOURCE = "net/minecraft/world/entity/monster/Vex.java"
        const val TARGET_VEX_SHA256 = "a459d590ad0a5ff8e78df221779b41b500daafcf35b5271a0ae33a0837ae9fe9"
        const val TARGET_SHULKER_BULLET = "net.minecraft.world.entity.projectile.ShulkerBullet"
        const val TARGET_SHULKER_BULLET_SOURCE = "net/minecraft/world/entity/projectile/ShulkerBullet.java"
        const val TARGET_SHULKER_BULLET_SHA256 = "d68105115150056f1a2bcea1ead6ffa5416e6b030c0213cc8228fec4d7efbc96"
        val TARGET_NATIVE_GATE_OVERRIDES = setOf(TARGET_VEX, TARGET_SHULKER_BULLET)
        const val MINECRAFT_ENTITY_PREFIX = "net.minecraft.world.entity."
        const val JAVA_OBJECT = "java.lang.Object"
        const val OLD_SYNC = "hasImpulse"
        const val NEW_SYNC = "needsSync"
        const val OLD_ARROW = "net.minecraft.world.entity.projectile.AbstractArrow"
        const val TARGET_ARROW = "net.minecraft.world.entity.projectile.arrow.AbstractArrow"
        const val TARGET_ARROW_SOURCE = "net/minecraft/world/entity/projectile/arrow/AbstractArrow.java"
        const val TARGET_ARROW_SHA256 = "8ab93b8529d55ff36b8d9bea0857e48ec3a4df178a7f15d96bc9c81e43b8c693"
        const val IN_GROUND = "inGround"
        const val IN_GROUND_GETTER = "isInGround"
        const val BASE_DAMAGE = "getBaseDamage"
    }
}
