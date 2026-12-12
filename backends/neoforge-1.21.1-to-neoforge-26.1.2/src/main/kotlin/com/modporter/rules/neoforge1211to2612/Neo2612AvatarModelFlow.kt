package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import java.util.IdentityHashMap

/**
 * Carries the native avatar model and its per-invocation render state through a legacy
 * mixin's private model-transform setup. This is selected by the source allocation,
 * storage and use graph, never by a mod/package/class name. No state is synthesized.
 */
internal class Neo2612AvatarModelFlow(private val units: List<CompilationUnit>, private val types: TypeSolver) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val oldModelOwners = setOf(PLAYER_MODEL, HUMANOID_MODEL, ENTITY_MODEL)
    private val claims = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val nativeUnits = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    private val stateHooks = java.util.Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun ownsPlayerModel(unit: CompilationUnit): Boolean = unit in nativeUnits
    fun takesState(method: MethodDeclaration): Boolean = method in stateHooks
    fun claimedNodes(): Set<Node> = claims
    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun owner(type: Type): String? = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
    private fun variable(expression: NameExpr): Node? {
        val declaration = runCatching { expression.resolve().toAst().orElse(null) }.getOrNull()
        return if (declaration is VariableDeclarationExpr) {
            declaration.variables.singleOrNull { it.nameAsString == expression.nameAsString }
        } else declaration
    }
    private fun underlying(expression: Expression): Expression = generateSequence(expression) {
        (it as? EnclosedExpr)?.inner
    }.last()
    private fun isSelfModelCast(expression: Expression): Boolean {
        val cast = underlying(expression) as? CastExpr ?: return false
        val upcast = underlying(cast.expression) as? CastExpr ?: return false
        return owner(cast.type) == PLAYER_MODEL && owner(upcast.type) == "java.lang.Object" &&
            (underlying(upcast.expression) as? ThisExpr)?.typeName?.isEmpty == true
    }

    /** Runs while every source node is still bound, and only after the existing injection contract proved the legacy hook. */
    fun bind(unit: CompilationUnit, mixin: ClassOrInterfaceDeclaration, head: MethodDeclaration) {
        val headBody = head.body.orElseThrow()
        val casts = headBody.findAll(CastExpr::class.java).filter(::isSelfModelCast)
        if (casts.isEmpty()) return
        val ctorBindings = headBody.findAll(ObjectCreationExpr::class.java).flatMap { call ->
            call.arguments.mapIndexedNotNull { index, argument ->
                val name = argument as? NameExpr ?: return@mapIndexedNotNull null
                val local = variable(name) as? VariableDeclarator ?: return@mapIndexedNotNull null
                if (owner(local.type) != PLAYER_MODEL || !local.initializer.map(::isSelfModelCast).orElse(false)) return@mapIndexedNotNull null
                Triple(call, index, local)
            }
        }
        // A mixin that only manipulates its own model need not create a transport.
        if (ctorBindings.isEmpty()) return
        val where = "${mixin.nameAsString}#${head.nameAsString}"
        fun demand(ok: Boolean, why: String) = require(ok) { "$where: $why" }
        demand(ctorBindings.size == 1 && casts.size == 1, "native PlayerModel has multiple casts or constructor destinations")
        val (call, slot, local) = ctorBindings.single()
        demand(call.anonymousClassBody.isEmpty && call.scope.isEmpty && call.typeArguments.isEmpty,
            "native model allocation is not a plain project constructor")
        val constructed = owner(call.type)
        val candidates = units.flatMap { candidate ->
            candidate.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .mapNotNull { type -> type.takeIf { it.fullyQualifiedName.orElse(null) == constructed }?.let { candidate to it } }
        }
        demand(constructed != null && candidates.size == 1, "native PlayerModel escapes to a constructor outside the source project")
        val (storageUnit, storage) = candidates.single()
        demand(storage !== mixin && !storage.isInterface && storage.extendedTypes.isEmpty() && storage.implementedTypes.isEmpty(),
            "native model destination has an unsupported hierarchy")
        val constructors = storage.constructors
        demand(constructors.size == 1, "native model destination must have a single constructor")
        val constructor = constructors.single()
        demand(constructor.parameters.size == call.arguments.size && owner(constructor.getParameter(slot).type) == PLAYER_MODEL,
            "native model argument does not bind the constructor model parameter")
        val modelParameter = constructor.getParameter(slot)
        val fields = storage.fields.filter { it.variables.any { field -> owner(field.type) == PLAYER_MODEL } }
        demand(fields.size == 1 && fields.single().isPrivate && fields.single().isFinal && !fields.single().isStatic &&
            fields.single().variables.size == 1, "native model must be kept in one private final instance field")
        val modelField = fields.single().variables.single()
        demand(modelField.initializer.isEmpty, "native model storage has a competing initializer")
        val assignment = constructor.body.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
            .filterIsInstance<AssignExpr>().singleOrNull { assignment ->
                val lhs = assignment.target as? FieldAccessExpr
                val rhs = assignment.value as? NameExpr
                lhs != null && lhs.nameAsString == modelField.nameAsString && lhs.scope is ThisExpr &&
                    (lhs.scope as ThisExpr).typeName.isEmpty && rhs != null && variable(rhs) === modelParameter &&
                    assignment.operator == AssignExpr.Operator.ASSIGN
            }
        demand(assignment != null, "native model field is not assigned directly from the selected constructor argument")
        val assign = requireNotNull(assignment)
        demand(constructor.findAll(NameExpr::class.java).filter { it.nameAsString == modelParameter.nameAsString }
            .all { it === assign.value }, "native model constructor parameter escapes its private storage")
        val get = storage.methods.filter { owner(it.type) == PLAYER_MODEL }
        demand(get.size == 1, "native model storage must expose one exact field getter")
        val getter = get.single()
        val result = getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
        val returned = result?.expression?.orElse(null) as? NameExpr
        demand(getter.isPublic && !getter.isStatic && getter.parameters.isEmpty() && returned != null &&
            refersToField(returned, modelField),
            "native model getter must directly return the stored field")

        val permitted = listOf(modelField.type, modelParameter.type, getter.type)
        demand(storageUnit.findAll(ClassOrInterfaceType::class.java).filter { owner(it) == PLAYER_MODEL }
            .all { type -> permitted.any { it === type } && type.typeArguments.isEmpty && type.scope.isEmpty },
            "another PlayerModel role would share the native import")
        demand(storageUnit.imports.count { it.nameAsString == PLAYER_MODEL && !it.isStatic && !it.isAsterisk } == 1 &&
            storageUnit.imports.none { it.isStatic && it.nameAsString.startsWith("$PLAYER_MODEL.") } &&
            storageUnit.findAll(NameExpr::class.java).none { it.nameAsString == "PlayerModel" },
            "native PlayerModel use requires an exclusive unaliased regular import")
        demand(!ownsPlayerModel(storageUnit), "multiple native model flows overlap one compilation unit")

        var allocations = 0
        val targetModelOwners = Neo2612AccessTransformers.targetHierarchy(TARGET_PLAYER_MODEL)
        val displaced = mutableListOf<Pair<FieldAccessExpr, MethodCallExpr>>()
        for (source in units) {
            for (base in source.findAll(ClassOrInterfaceDeclaration::class.java).flatMap { it.extendedTypes }) {
                if (base.nameAsString != storage.nameAsString) continue
                val bound = owner(base)
                demand(bound != null && bound != constructed, "subclassing the native model storage changes its dispatch: $base")
            }
            demand(source.findAll(StringLiteralExpr::class.java).none {
                val literal = it.asString()
                literal == constructed || literal == getter.nameAsString || literal == storage.nameAsString
            }, "a string names the native model storage or getter and may be reflective")
            demand(source.findAll(MethodCallExpr::class.java).none { it.nameAsString in reflectionLookups },
                "potential reflection can reach the native model storage or getter")
            for (creation in source.findAll(ObjectCreationExpr::class.java)) {
                if (creation.type.nameAsString != storage.nameAsString) continue
                val constructionType = owner(creation.type)
                demand(constructionType != null, "cannot bind a possible native model constructor: $creation")
                if (constructionType != constructed) continue
                demand(creation === call, "native model storage also receives a different allocation")
                allocations++
            }
            for (reference in source.findAll(MethodReferenceExpr::class.java)) {
                demand(reference.identifier != getter.nameAsString &&
                    !(reference.identifier == "new" && reference.scope.toString().substringAfterLast('.') == storage.nameAsString),
                    "a model getter/constructor reference hides model consumers")
            }
            for (accessor in source.findAll(MethodCallExpr::class.java).filter { it.nameAsString == getter.nameAsString }) {
                val description = runCatching { Neo2612Resolution.method(accessor, types) }.getOrNull()
                demand(description != null, "cannot bind a possible native model getter call: $accessor")
                if (description?.declaringType()?.qualifiedName != constructed) continue
                demand(accessor.arguments.isEmpty(), "native model getter must have no arguments")
                val use = accessor.parentNode.orElse(null)
                if (use is FieldAccessExpr && use.scope === accessor && use.nameAsString in stateFields) {
                    proveStateRead(use, head, targetModelOwners, where)
                    displaced += use to accessor
                } else {
                    demand(validTargetModelMember(use, accessor, targetModelOwners), "native PlayerModel escapes or has no exact target member: $accessor")
                }
            }
        }
        demand(allocations == 1, "native model allocation could not be resolved uniquely in project sources")
        val localUses = headBody.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString }
        demand(localUses.size == 1 && localUses.single() === call.getArgument(slot),
            "native setupAnim model local escapes its single allocation")
        val moveField = modelField.nameAsString
        for (read in storage.findAll(NameExpr::class.java).filter { it.nameAsString == moveField }) {
            if (read === returned) continue
            if (!refersToField(read, modelField)) {
                demand(variable(read) != null, "cannot bind possible native model storage read: $read")
                continue
            }
            demand(validTargetModelMember(read.parentNode.orElse(null), read, targetModelOwners), "native model storage has an unproven member/escape: $read")
        }
        for (read in storage.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == moveField }) {
            if (read === assign.target) continue
            val receiver = read.scope as? ThisExpr ?: continue
            if (receiver.typeName.isEmpty) demand(validTargetModelMember(read.parentNode.orElse(null), read, targetModelOwners),
                "native model storage has an unproven qualified member/escape: $read")
        }
        demand(displaced.isNotEmpty(), "native avatar model storage has no bound displaced state consumers")
        demand(storage.fields.none { field -> field.variables.any { it.nameAsString == STATE_NAME } } &&
            constructor.parameters.none { it.nameAsString == STATE_NAME } &&
            head.findAll(VariableDeclarator::class.java).none { it.nameAsString == STATE_NAME } &&
            head.parameters.none { it.nameAsString == STATE_NAME } &&
            stateFields.keys.all { name -> storage.methods.none { it.nameAsString == stateAccessor(name) } },
            "frame transport identifier is already in use")
        val retainedSuper = validateMixinSuperclass(mixin, where)
        nativeUnits.add(storageUnit)
        claims += permitted
        stateHooks += head
        add(unit) {
            retainedSuper?.let { (base, delegated) ->
                // Retarget the generic, preserving the original superclass shape and forwarding constructor.
                val parameterized = StaticJavaParser.parseClassOrInterfaceType("$HUMANOID_MODEL<$AVATAR_STATE>")
                check(base.replace(parameterized)) { "Cannot project the legacy humanoid superclass" }
                check(delegated.body.statements.size == 1)
            }
            call.addArgument(NameExpr(STATE_NAME))
        }
        add(storageUnit) {
            storageUnit.imports.single { !it.isStatic && !it.isAsterisk && it.nameAsString == PLAYER_MODEL }.setName(TARGET_PLAYER_MODEL)
            storage.addMember(StaticJavaParser.parseBodyDeclaration("private final $AVATAR_STATE $STATE_NAME;"))
            constructor.addParameter(StaticJavaParser.parseType(AVATAR_STATE), STATE_NAME)
            constructor.body.addStatement(StaticJavaParser.parseStatement("this.$STATE_NAME = $STATE_NAME;"))
            for (name in displaced.map { it.first.nameAsString }.toSet()) {
                val resultType = if (name == "attackTime") "float" else "$HUMANOID_MODEL.ArmPose"
                storage.addMember(StaticJavaParser.parseBodyDeclaration(
                    "public final $resultType ${stateAccessor(name)}() { return this.$STATE_NAME.$name; }"))
            }
        }
        for ((read, accessor) in displaced) {
            val readUnit = read.findCompilationUnit().orElseThrow()
            val receiver = accessor.scope.orElse(null)
            val name = stateAccessor(read.nameAsString)
            add(readUnit) {
                val replacement = MethodCallExpr(name)
                check(read.replace(replacement)) { "Cannot replace proved native state field read: $read" }
                if (receiver != null) replacement.setScope(receiver)
            }
        }
    }

    private fun validateMixinSuperclass(mixin: ClassOrInterfaceDeclaration, where: String):
        Pair<ClassOrInterfaceType, com.github.javaparser.ast.body.ConstructorDeclaration>? {
        if (mixin.extendedTypes.isEmpty()) return null
        val base = mixin.extendedTypes.singleOrNull()
        val oldTypeArgument = base?.typeArguments?.orElse(null)?.singleOrNull()
        val resolved = oldTypeArgument?.resolve()
        require(base != null && owner(base) == HUMANOID_MODEL && resolved != null && resolved.isTypeVariable &&
            resolved.erasure().describe() == LIVING_ENTITY && mixin.constructors.size == 1) {
            "$where: avatar mixin does not extend the legacy humanoid model over a LivingEntity"
        }
        val constructor = mixin.constructors.single()
        val delegated = constructor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt
        require(constructor.parameters.size == 1 && owner(constructor.getParameter(0).type) == MODEL_PART &&
            delegated != null && !delegated.isThis && delegated.arguments.size == 1 &&
            (delegated.getArgument(0) as? NameExpr)?.let(::variable) === constructor.getParameter(0) &&
            mixin.findAll(SuperExpr::class.java).isEmpty()) {
            "$where: avatar mixin superclass constructor/method behavior requires separate transport"
        }
        require(Neo2612AccessTransformers.targetMembers('M', HUMANOID_MODEL, "<init>").any {
            it.descriptor == "($MODEL_PART_DESC)V" && it.access == "public"
        }) { "$where: target HumanoidModel cannot construct from the original ModelPart" }
        // Inherited legacy fields/methods could have depended on the old type argument; don't erase them.
        for (call in mixin.findAll(MethodCallExpr::class.java).filter {
            it.scope.isEmpty || (it.scope.orElse(null) as? ThisExpr)?.typeName?.isEmpty == true
        }) {
            require(runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName !in oldModelOwners }
                .getOrDefault(false)) { "$where: inherited legacy model call needs its own mapping: $call" }
        }
        for (access in mixin.findAll(FieldAccessExpr::class.java).filter { (it.scope as? ThisExpr)?.typeName?.isEmpty == true }) {
            val bound = runCatching { Neo2612Resolution.field(access, types).asField().declaringType().qualifiedName }.getOrNull()
            require(bound != null && bound !in oldModelOwners) {
                "$where: inherited legacy model field needs its own mapping: $access"
            }
        }
        for (name in mixin.findAll(NameExpr::class.java)) {
            val declared = runCatching { name.resolve() }.getOrNull()
            require(declared == null || !declared.isField || declared.asField().declaringType().qualifiedName !in oldModelOwners) {
                "$where: inherited legacy model field needs its own mapping: $name"
            }
        }
        return base to constructor
    }

    private fun proveStateRead(use: FieldAccessExpr, head: MethodDeclaration, modelOwners: Set<String>, where: String) {
        val descriptor = stateFields.getValue(use.nameAsString)
        val lvalue = generateSequence<Expression>(use) { expression ->
            (expression.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === expression }
        }.last()
        val parent = lvalue.parentNode.orElse(null)
        val isWrite = parent is AssignExpr && parent.target === lvalue ||
            parent is UnaryExpr && parent.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        require(!isWrite && use.findAncestor(MethodDeclaration::class.java).orElse(null) !== head) {
            "$where: write or HEAD-time state access requires separate evidence: $use"
        }
        require(modelOwners.none { Neo2612AccessTransformers.targetMembers('F', it, use.nameAsString).isNotEmpty() }) {
            "$where: target native model still exposes this state and does not require projection: $use"
        }
        val sourceField = Neo2612Resolution.field(use, types)
        require(sourceField.isField && !sourceField.asField().isStatic &&
            sourceField.asField().declaringType().qualifiedName in oldModelOwners &&
            sourceField.type.describe() == (if (use.nameAsString == "attackTime") "float" else "$HUMANOID_MODEL.ArmPose")) {
            "$where: the displaced field is not the corresponding source model state: $use"
        }
        val inherited = Neo2612AccessTransformers.targetHierarchy(AVATAR_STATE)
            .flatMap { owner -> Neo2612AccessTransformers.targetMembers('F', owner, use.nameAsString).map { owner to it } }
            .singleOrNull()
        require(inherited != null && inherited.first == ARMED_STATE &&
            inherited.second.access == "public" && inherited.second.descriptor == descriptor) {
            "$where: the corresponding 26.1.2 avatar frame field is missing or ambiguous: $use"
        }
    }

    private fun refersToField(name: NameExpr, field: VariableDeclarator): Boolean {
        val declaration = variable(name)
        return declaration === field || (declaration === field.parentNode.orElse(null)) ||
            runCatching {
                val resolved = name.resolve()
                val enclosing = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                resolved.isField && resolved.asField().declaringType().qualifiedName == enclosing.fullyQualifiedName.orElseThrow() &&
                    resolved.name == field.nameAsString
            }.getOrDefault(false)
    }

    private fun validTargetModelMember(use: Node?, receiver: Expression, targetModelOwners: Set<String>): Boolean {
        val (kind, name, desc) = when {
            use is FieldAccessExpr && use.scope === receiver -> Triple('F', use.nameAsString, MODEL_PART_DESC)
            use is MethodCallExpr && use.scope.orElse(null) === receiver && use.arguments.isEmpty() && use.nameAsString == "getHead" ->
                Triple('M', "getHead", "()$MODEL_PART_DESC")
            else -> return false
        }
        val sourceType = runCatching {
            val bound = when (use) {
                is FieldAccessExpr -> {
                    val f = Neo2612Resolution.field(use, types).asField()
                    f.type.describe().takeIf { !f.isStatic && f.declaringType().qualifiedName in oldModelOwners }
                }
                is MethodCallExpr -> {
                    val method = Neo2612Resolution.method(use, types)
                    method.returnType.describe().takeIf {
                        !method.isStatic && method.declaringType().qualifiedName in oldModelOwners + HEADED_MODEL
                    }
                }
                else -> null
            }
            bound == MODEL_PART
        }.getOrDefault(false)
        return sourceType && targetModelOwners.any { owner ->
            Neo2612AccessTransformers.targetMembers(kind, owner, name).any { it.descriptor == desc && it.access == "public" }
        }
    }

    private fun stateAccessor(field: String) = "modporter\$state_" + field

    companion object {
        const val PLAYER_MODEL = "net.minecraft.client.model.PlayerModel"
        const val TARGET_PLAYER_MODEL = "net.minecraft.client.model.player.PlayerModel"
        const val AVATAR_STATE = "net.minecraft.client.renderer.entity.state.AvatarRenderState"
        const val STATE_NAME = "modporterAvatarFrame"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val HUMANOID_MODEL = "net.minecraft.client.model.HumanoidModel"
        private const val ENTITY_MODEL = "net.minecraft.client.model.EntityModel"
        private const val HEADED_MODEL = "net.minecraft.client.model.HeadedModel"
        private const val MODEL_PART = "net.minecraft.client.model.geom.ModelPart"
        private const val MODEL_PART_DESC = "Lnet/minecraft/client/model/geom/ModelPart;"
        private const val ARMED_STATE = "net.minecraft.client.renderer.entity.state.ArmedEntityRenderState"
        private val reflectionLookups = setOf("getMethod", "getMethods", "getDeclaredMethod", "getDeclaredMethods",
            "getConstructor", "getConstructors", "getDeclaredConstructor", "getDeclaredConstructors",
            "findVirtual", "findSpecial", "findConstructor", "findStatic")
        private val stateFields = mapOf("attackTime" to "F", "leftArmPose" to "Lnet/minecraft/client/model/HumanoidModel\$ArmPose;",
            "rightArmPose" to "Lnet/minecraft/client/model/HumanoidModel\$ArmPose;")
    }
}
