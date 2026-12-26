// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.EmptyStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Generic 1.21.1 -> 26.1.2 entity, AI, navigation, block-property, bucket, and lazy tag-ingredient contracts
 * (zero reflection, pure 26.1.2 public APIs + pinned Mixin @Accessor where a vanilla field became private).
 */
internal class Neo2612EntityWorldContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private val modId by lazy { Neo2612ModMetadata.supportOwner(project) ?: Neo2612Datagen().modId(project) }
    private val compatPkg by lazy { "com.modporter.generated.$modId.v2612.compat" }
    private val helperFqn by lazy { "$compatPkg.LegacyEntityWorldBridge" }

    private var bridgeUsed = false
    private var squidMovementUsed = false
    private var followBoatUsed = false
    private val lateEditedUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())

    // Pre-recorded candidates from pristine 1.21.1 AST so lateActions needs no symbol solving on mutated trees.
    private val nearbyCandidates = IdentityHashMap<CompilationUnit, MutableList<MethodCallExpr>>()
    private val tagIngredientCandidates = IdentityHashMap<CompilationUnit, MutableList<MethodCallExpr>>()

    // Project classes that declare their own legacy 1.21.1 method overloads.
    private val projectLerpMotion3Owners: Set<String> by lazy {
        collectDeclaringClasses { m ->
            m.nameAsString == "lerpMotion" && m.parameters.size == 3 &&
                m.parameters.all { it.typeAsString == "double" }
        }
    }
    private val projectAwardKillScore3Owners: Set<String> by lazy {
        collectDeclaringClasses { m -> m.nameAsString == "awardKillScore" && m.parameters.size == 3 }
    }
    private val projectEquipmentDropChanceOwners: Set<String> by lazy {
        collectDeclaringClasses { m -> m.nameAsString == "getEquipmentDropChance" && m.parameters.size == 1 }
    }
    private val projectNeutralAngerOwners: Set<String> by lazy {
        collectDeclaringClasses { m ->
            (m.nameAsString == "getRemainingPersistentAngerTime" && m.parameters.isEmpty()) ||
                (m.nameAsString == "setRemainingPersistentAngerTime" && m.parameters.size == 1)
        }
    }

    fun hasLateEdit(unit: CompilationUnit): Boolean = unit in lateEditedUnits

    private fun collectDeclaringClasses(predicate: (MethodDeclaration) -> Boolean): Set<String> {
        val out = mutableSetOf<String>()
        for (u in units) {
            for (decl in u.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (decl.isInterface) continue
                if (decl.methods.any(predicate)) {
                    runCatching { decl.resolve().qualifiedName }.getOrNull()?.let { out += it }
                }
            }
        }
        return out
    }

    private fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean {
        if (decl.qualifiedName == targetFqn) return true
        return runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)
    }

    private fun exprTypeFqn(expr: Expression): String? =
        runCatching { Neo2612Resolution.type(expr, types) }.getOrNull()
            ?.takeIf { it.isReferenceType }
            ?.asReferenceType()?.qualifiedName

    private fun exprIsSubtype(expr: Expression, targetFqn: String): Boolean {
        val resolved = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull() ?: return false
        if (!resolved.isReferenceType) return false
        val ref = resolved.asReferenceType()
        if (ref.qualifiedName == targetFqn) return true
        return runCatching { ref.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)
    }

    private fun enclosingClassFqn(node: com.github.javaparser.ast.Node): String? =
        node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?.let { runCatching { it.resolve().qualifiedName }.getOrNull() }

    private fun enclosingClassDecl(node: com.github.javaparser.ast.Node): ResolvedReferenceTypeDeclaration? =
        node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?.let { runCatching { it.resolve() }.getOrNull() }

    private fun hasOverride(method: MethodDeclaration): Boolean =
        method.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" }

    private fun stripOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Override" }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()

        // 1. Class-level declaration contracts.
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            val isEntity = isSubtype(resolved, ENTITY)
            val isMob = isSubtype(resolved, MOB)
            val isLeashable = isSubtype(resolved, LEASHABLE)
            val isPathNav = isSubtype(resolved, PATH_NAVIGATION)
            val isBucket = isSubtype(resolved, BUCKET_ITEM)
            val isDispensible = isSubtype(resolved, DISPENSIBLE_CONTAINER_ITEM)

            if (isEntity) {
                for (method in decl.methods) {
                    // (a) Entity#lerpMotion(double, double, double) -> add Vec3 override forwarder.
                    if (method.nameAsString == "lerpMotion" && method.parameters.size == 3 &&
                        !method.isStatic && !method.isPrivate &&
                        method.parameters.all { it.typeAsString == "double" }
                    ) {
                        actions += {
                            if (method.parentNode.isPresent && decl.methods.none { it.nameAsString == "lerpMotion" && it.parameters.size == 1 }) {
                                stripOverride(method)
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public void lerpMotion(net.minecraft.world.phys.Vec3 modporterMotion) { this.lerpMotion(modporterMotion.x, modporterMotion.y, modporterMotion.z); }"
                                ))
                            }
                        }
                    }
                    // (b) Entity#awardKillScore(Entity, int, DamageSource) -> add 2-arg override forwarder.
                    if (method.nameAsString == "awardKillScore" && method.parameters.size == 3 &&
                        !method.isStatic && !method.isPrivate &&
                        method.getParameter(1).typeAsString == "int"
                    ) {
                        actions += {
                            if (method.parentNode.isPresent && decl.methods.none { it.nameAsString == "awardKillScore" && it.parameters.size == 2 }) {
                                stripOverride(method)
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public void awardKillScore(net.minecraft.world.entity.Entity modporterVictim, net.minecraft.world.damagesource.DamageSource modporterSource) { this.awardKillScore(modporterVictim, 0, modporterSource); }"
                                ))
                            }
                        }
                    }
                    // (c) Entity#getArmorSlots() removed in 26.1.2.
                    if (method.nameAsString == "getArmorSlots" && method.parameters.isEmpty() && hasOverride(method)) {
                        actions += { if (method.parentNode.isPresent) stripOverride(method) }
                    }
                    // (d) Entity#getLeashOffset() moved to Leashable in 26.1.2.
                    if (method.nameAsString == "getLeashOffset" && method.parameters.isEmpty() && !isLeashable && hasOverride(method)) {
                        actions += { if (method.parentNode.isPresent) stripOverride(method) }
                    }
                }
            }

            // (e) Mob#getEquipmentDropChance(EquipmentSlot) -> override getDropChances() forwarding through super.
            if (isMob) {
                val dropChanceMethod = decl.methods.firstOrNull {
                    it.nameAsString == "getEquipmentDropChance" && it.parameters.size == 1 && !it.isStatic && !it.isPrivate &&
                        it.getParameter(0).type.asString().substringAfterLast('.') == "EquipmentSlot"
                }
                if (dropChanceMethod != null && decl.methods.none { it.nameAsString == "getDropChances" && it.parameters.isEmpty() }) {
                    actions += {
                        if (dropChanceMethod.parentNode.isPresent) {
                            stripOverride(dropChanceMethod)
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                """
                                @Override
                                public net.minecraft.world.entity.DropChances getDropChances() {
                                    net.minecraft.world.entity.DropChances modporterChances = super.getDropChances();
                                    for (net.minecraft.world.entity.EquipmentSlot modporterSlot : net.minecraft.world.entity.EquipmentSlot.values()) {
                                        modporterChances = modporterChances.withEquipmentChance(modporterSlot, this.getEquipmentDropChance(modporterSlot));
                                    }
                                    return modporterChances;
                                }
                                """.trimIndent()
                            ))
                        }
                    }
                }
            }

            // (f) Concrete direct PathNavigation subclasses need abstract canNavigateGround().
            if (isPathNav && !decl.isAbstract) {
                val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
                val inheritsConcreteNav = ancestors.any { it in CONCRETE_PATH_NAVIGATIONS }
                val hasCanNavigateGround = decl.methods.any { it.nameAsString == "canNavigateGround" && it.parameters.isEmpty() } ||
                    runCatching { resolved.allMethods.any { it.name == "canNavigateGround" && it.declaration.numberOfParams == 0 && !it.declaration.isAbstract } }.getOrDefault(false)
                if (!inheritsConcreteNav && !hasCanNavigateGround) {
                    actions += {
                        if (decl.methods.none { it.nameAsString == "canNavigateGround" && it.parameters.isEmpty() }) {
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                "@Override public boolean canNavigateGround() { return false; }"
                            ))
                        }
                    }
                }
            }

            // (g) DispensibleContainerItem#emptyContents and checkExtraContent widened param 0 from Player to LivingEntity.
            // BucketItem subclasses are already widened in-place by Neo2612WorldAndUiContracts#bucketUsers.
            if (isDispensible) {
                val emptyMethod = if (!isBucket) decl.methods.firstOrNull {
                    it.nameAsString == "emptyContents" && it.parameters.size == 4 && !it.isStatic && !it.isPrivate &&
                        it.getParameter(0).type.asString().substringAfterLast('.') == "Player"
                } else null
                if (emptyMethod != null && decl.methods.none {
                        it.nameAsString == "emptyContents" && it.parameters.size == 4 &&
                            it.getParameter(0).type.asString().substringAfterLast('.') == "LivingEntity"
                    }) {
                    actions += {
                        if (emptyMethod.parentNode.isPresent &&
                            emptyMethod.getParameter(0).type.asString().substringAfterLast('.') == "Player" &&
                            decl.methods.none {
                                it.nameAsString == "emptyContents" && it.parameters.size == 4 &&
                                    it.getParameter(0).type.asString().substringAfterLast('.') == "LivingEntity"
                            }
                        ) {
                            stripOverride(emptyMethod)
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                """
                                @Override
                                public boolean emptyContents(
                                    net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity modporterEntity,
                                    net.minecraft.world.level.Level modporterLevel,
                                    net.minecraft.core.BlockPos modporterPos,
                                    net.minecraft.world.phys.@org.jspecify.annotations.Nullable BlockHitResult modporterHit
                                ) {
                                    return this.emptyContents(
                                        modporterEntity instanceof net.minecraft.world.entity.player.Player ? (net.minecraft.world.entity.player.Player) modporterEntity : null,
                                        modporterLevel,
                                        modporterPos,
                                        modporterHit
                                    );
                                }
                                """.trimIndent()
                            ))
                        }
                    }
                }
                val extraMethod = decl.methods.firstOrNull {
                    it.nameAsString == "checkExtraContent" && it.parameters.size == 4 && !it.isStatic && !it.isPrivate &&
                        it.getParameter(0).type.asString().substringAfterLast('.') == "Player"
                }
                if (extraMethod != null && decl.methods.none {
                        it.nameAsString == "checkExtraContent" && it.parameters.size == 4 &&
                            it.getParameter(0).type.asString().substringAfterLast('.') == "LivingEntity"
                    }) {
                    actions += {
                        if (extraMethod.parentNode.isPresent &&
                            extraMethod.getParameter(0).type.asString().substringAfterLast('.') == "Player" &&
                            decl.methods.none {
                                it.nameAsString == "checkExtraContent" && it.parameters.size == 4 &&
                                    it.getParameter(0).type.asString().substringAfterLast('.') == "LivingEntity"
                            }
                        ) {
                            stripOverride(extraMethod)
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                """
                                @Override
                                public void checkExtraContent(
                                    net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity modporterEntity,
                                    net.minecraft.world.level.Level modporterLevel,
                                    net.minecraft.world.item.ItemStack modporterStack,
                                    net.minecraft.core.BlockPos modporterPos
                                ) {
                                    this.checkExtraContent(
                                        modporterEntity instanceof net.minecraft.world.entity.player.Player ? (net.minecraft.world.entity.player.Player) modporterEntity : null,
                                        modporterLevel,
                                        modporterStack,
                                        modporterPos
                                    );
                                }
                                """.trimIndent()
                            ))
                        }
                    }
                }
            }
        }

        // 2. FollowBoatGoal type/import relocation to generated LegacyFollowBoatGoal.
        val importsFollowBoat = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == FOLLOW_BOAT_GOAL }
        var unitUsesFollowBoat = false
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == FOLLOW_BOAT_GOAL) {
                unitUsesFollowBoat = true
                actions += { imp.remove() }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString != "FollowBoatGoal") continue
            val qn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (qn == FOLLOW_BOAT_GOAL || (qn == null && importsFollowBoat)) {
                unitUsesFollowBoat = true
                actions += {
                    if (cit.parentNode.isPresent) {
                        val replacement = StaticJavaParser.parseClassOrInterfaceType("$compatPkg.LegacyFollowBoatGoal")
                        when (val owner = cit.parentNode.get()) {
                            is ObjectCreationExpr -> if (owner.type === cit) owner.setType(replacement) else cit.replace(replacement)
                            is com.github.javaparser.ast.body.VariableDeclarator -> if (owner.type === cit) owner.setType(replacement) else cit.replace(replacement)
                            is com.github.javaparser.ast.body.Parameter -> if (owner.type === cit) owner.setType(replacement) else cit.replace(replacement)
                            is MethodDeclaration -> if (owner.type === cit) owner.setType(replacement) else cit.replace(replacement)
                            else -> cit.replace(replacement)
                        }
                    }
                }
            }
        }
        if (unitUsesFollowBoat) {
            followBoatUsed = true
        }

        // 3. Field accesses: LiquidBlock.STABLE_SHAPE, bare lastHurtByPlayerTime, dead LivingEntity.rotOffs writes.
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "STABLE_SHAPE") {
                val scText = fa.scope.toString()
                val owner = runCatching { Neo2612Resolution.field(fa, types).asField().declaringType().qualifiedName }.getOrNull()
                if (owner == LIQUID_BLOCK || (owner == null && (scText == "LiquidBlock" || scText == LIQUID_BLOCK))) {
                    actions += {
                        if (fa.parentNode.isPresent) {
                            fa.replace(StaticJavaParser.parseExpression("net.minecraft.world.level.block.Block.column(16.0, 0.0, 8.0)"))
                        }
                    }
                }
            }
        }
        for (ne in unit.findAll(NameExpr::class.java)) {
            if (ne.nameAsString == "lastHurtByPlayerTime") {
                val resolved = runCatching { ne.resolve() }.getOrNull()
                if (resolved != null && resolved.isField && resolved.asField().declaringType().qualifiedName == LIVING_ENTITY) {
                    actions += { if (ne.parentNode.isPresent) ne.setName("lastHurtByPlayerMemoryTime") }
                }
            }
        }
        val rotOffsReads = unit.findAll(FieldAccessExpr::class.java).count { fa ->
            fa.nameAsString == "rotOffs" && (fa.parentNode.orElse(null) as? AssignExpr)?.target !== fa
        } + unit.findAll(NameExpr::class.java).count { ne ->
            ne.nameAsString == "rotOffs" && (ne.parentNode.orElse(null) as? AssignExpr)?.target !== ne
        }
        if (rotOffsReads == 0) {
            for (stmt in unit.findAll(ExpressionStmt::class.java)) {
                val assign = stmt.expression as? AssignExpr ?: continue
                val isRotOffsTarget = when (val t = assign.target) {
                    is FieldAccessExpr -> t.nameAsString == "rotOffs" && exprIsSubtype(t.scope, LIVING_ENTITY)
                    is NameExpr -> t.nameAsString == "rotOffs" && runCatching {
                        val r = t.resolve()
                        r.isField && r.asField().declaringType().qualifiedName == LIVING_ENTITY
                    }.getOrDefault(false)
                    else -> false
                }
                if (isRotOffsTarget) {
                    actions += {
                        if (stmt.parentNode.isPresent) {
                            if (stmt.parentNode.get() is BlockStmt) stmt.remove() else stmt.replace(EmptyStmt())
                        }
                    }
                }
            }
        }

        // 4. Method calls.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val scope = call.scope.orElse(null)
            when (name) {
                "lerpMotion" -> if (call.arguments.size == 3) {
                    val isSuper = scope is SuperExpr
                    val onEntity = isSuper && enclosingClassDecl(call)?.let { isSubtype(it, ENTITY) } == true ||
                        (scope != null && !isSuper && exprIsSubtype(scope, ENTITY) &&
                            !(scope is ThisExpr && enclosingClassFqn(call) in projectLerpMotion3Owners) &&
                            exprTypeFqn(scope) !in projectLerpMotion3Owners) ||
                        (scope == null && enclosingClassDecl(call)?.let { isSubtype(it, ENTITY) } == true &&
                            enclosingClassFqn(call) !in projectLerpMotion3Owners)
                    if (onEntity) {
                        actions += {
                            if (call.parentNode.isPresent && call.arguments.size == 3) {
                                val a0 = call.getArgument(0)
                                val a1 = call.getArgument(1)
                                val a2 = call.getArgument(2)
                                val vec = ObjectCreationExpr(
                                    null,
                                    StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.phys.Vec3"),
                                    NodeList()
                                )
                                call.setArguments(NodeList<Expression>(vec))
                                vec.addArgument(a0)
                                vec.addArgument(a1)
                                vec.addArgument(a2)
                            }
                        }
                    }
                }
                "awardKillScore" -> if (call.arguments.size == 3) {
                    val isSuper = scope is SuperExpr
                    val onEntity = (isSuper && enclosingClassDecl(call)?.let { isSubtype(it, ENTITY) } == true) ||
                        (scope != null && !isSuper && exprIsSubtype(scope, ENTITY) &&
                            !(scope is ThisExpr && enclosingClassFqn(call) in projectAwardKillScore3Owners) &&
                            exprTypeFqn(scope) !in projectAwardKillScore3Owners)
                    if (onEntity) {
                        actions += {
                            if (call.parentNode.isPresent && call.arguments.size == 3) {
                                call.getArgument(1).remove()
                            }
                        }
                    }
                }
                "shouldDropLoot" -> if (call.arguments.isEmpty()) {
                    val isSuper = scope is SuperExpr
                    val onLiving = (isSuper || scope == null || scope is ThisExpr) &&
                        enclosingClassDecl(call)?.let { isSubtype(it, LIVING_ENTITY) } == true
                    if (onLiving) {
                        actions += {
                            if (call.parentNode.isPresent && call.arguments.isEmpty()) {
                                val placeholder = NullLiteralExpr()
                                call.replace(placeholder)
                                val slCast = StaticJavaParser.parseExpression<Expression>("(net.minecraft.server.level.ServerLevel) this.level()")
                                call.addArgument(slCast)
                                val cond = StaticJavaParser.parseExpression<Expression>(
                                    "(this.level() instanceof net.minecraft.server.level.ServerLevel && $call)"
                                )
                                placeholder.replace(cond)
                            }
                        }
                    }
                }
                "dropFromLootTable", "dropEquipment", "dropExperience", "pickUpItem" -> {
                    val expectedArgs = when (name) {
                        "dropFromLootTable" -> 2
                        "dropEquipment" -> 0
                        "dropExperience" -> 1
                        "pickUpItem" -> 1
                        else -> -1
                    }
                    val reqBase = if (name == "pickUpItem") MOB else LIVING_ENTITY
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                    val isSelf = scope == null || scope is ThisExpr || scope is SuperExpr
                    if (call.arguments.size == expectedArgs && stmt != null && isSelf &&
                        enclosingClassDecl(call)?.let { isSubtype(it, reqBase) } == true
                    ) {
                        actions += {
                            if (stmt.parentNode.isPresent && call.parentNode.orElse(null) === stmt && call.arguments.size == expectedArgs) {
                                val placeholder = EmptyStmt()
                                stmt.replace(placeholder)
                                val replacementCall = MethodCallExpr(call.scope.orElse(null), call.nameAsString)
                                replacementCall.addArgument(StaticJavaParser.parseExpression<Expression>("(net.minecraft.server.level.ServerLevel) this.level()"))
                                call.arguments.toList().forEach { replacementCall.addArgument(it) }
                                val guard = StaticJavaParser.parseExpression<Expression>(
                                    "this.level() instanceof net.minecraft.server.level.ServerLevel"
                                )
                                val block = BlockStmt(NodeList(ExpressionStmt(replacementCall)))
                                placeholder.replace(IfStmt(guard, block, null))
                            }
                        }
                    }
                }
                "getEquipmentDropChance" -> if (call.arguments.size == 1) {
                    val isSuper = scope is SuperExpr && enclosingClassDecl(call)?.let { isSubtype(it, MOB) } == true
                    val isOtherMob = scope != null && scope !is SuperExpr && scope !is ThisExpr &&
                        exprIsSubtype(scope, MOB) && exprTypeFqn(scope) !in projectEquipmentDropChanceOwners
                    if (isSuper || isOtherMob) {
                        actions += {
                            if (call.parentNode.isPresent && call.arguments.size == 1) {
                                val liveSlot = call.getArgument(0)
                                val liveScope = call.scope.get()
                                val getChances = MethodCallExpr(null, "getDropChances")
                                val byEquip = MethodCallExpr(getChances, "byEquipment")
                                call.replace(byEquip)
                                getChances.setScope(liveScope)
                                byEquip.addArgument(liveSlot)
                            }
                        }
                    }
                }
                "getHandSlots" -> if (call.arguments.isEmpty() && scope != null && exprIsSubtype(scope, LIVING_ENTITY)) {
                    bridgeUsed = true
                    actions += {
                        if (call.parentNode.isPresent) {
                            val liveScope = call.scope.get()
                            val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "getHandSlots")
                            call.replace(rep)
                            rep.addArgument(liveScope)
                        }
                    }
                }
                "getRemainingPersistentAngerTime", "setRemainingPersistentAngerTime" -> {
                    val expectedArgs = if (name == "getRemainingPersistentAngerTime") 0 else 1
                    val ownedZeroReset = name == "setRemainingPersistentAngerTime" && call.arguments.size == 1 &&
                        call.getArgument(0).let { it.isIntegerLiteralExpr && it.asIntegerLiteralExpr().value == "0" } &&
                        scope is NameExpr && exprTypeFqn(scope) == NEUTRAL_MOB
                    if (!ownedZeroReset && call.arguments.size == expectedArgs && scope != null && scope !is SuperExpr &&
                        exprIsSubtype(scope, NEUTRAL_MOB) && exprTypeFqn(scope) !in projectNeutralAngerOwners
                    ) {
                        bridgeUsed = true
                        actions += {
                            if (call.parentNode.isPresent && call.nameAsString == name && call.arguments.size == expectedArgs) {
                                val liveScope = call.scope.get()
                                val liveArgs = call.arguments.toList()
                                val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), name)
                                call.replace(rep)
                                rep.addArgument(liveScope)
                                liveArgs.forEach { rep.addArgument(it) }
                            }
                        }
                    }
                }
                "test" -> if (call.arguments.size == 2 && scope != null && exprTypeFqn(scope) == TARGETING_CONDITIONS) {
                    bridgeUsed = true
                    actions += {
                        if (call.parentNode.isPresent && call.arguments.size == 2) {
                            val liveScope = call.scope.get()
                            val a0 = call.getArgument(0)
                            val a1 = call.getArgument(1)
                            val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "testTargeting")
                            call.replace(rep)
                            rep.addArgument(liveScope)
                            rep.addArgument(a0)
                            rep.addArgument(a1)
                        }
                    }
                }
                "getNearbyEntities" -> if (call.arguments.size == 4 && scope != null &&
                    exprIsSubtype(scope, ENTITY_GETTER) && !exprIsSubtype(scope, SERVER_LEVEL)
                ) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                    val isTargetingOverload = resolved?.let {
                        isSubtype(it.declaringType(), ENTITY_GETTER) &&
                            it.getParam(1).type.erasure().describe() == TARGETING_CONDITIONS
                    } ?: (exprTypeFqn(call.getArgument(1)) == TARGETING_CONDITIONS)
                    if (isTargetingOverload) {
                        nearbyCandidates.getOrPut(unit) { mutableListOf() } += call
                    }
                }
                "canEntityDestroy" -> if (call.arguments.size == 3 && scope != null &&
                    scope.toString().substringAfterLast('.') == "CommonHooks" &&
                    !exprIsSubtype(call.getArgument(0), SERVER_LEVEL)
                ) {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == COMMON_HOOKS || (owner == null && scope.toString() in setOf("CommonHooks", COMMON_HOOKS))) {
                        bridgeUsed = true
                        actions += {
                            if (call.parentNode.isPresent && call.arguments.size == 3) {
                                val a0 = call.getArgument(0)
                                val a1 = call.getArgument(1)
                                val a2 = call.getArgument(2)
                                val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "canEntityDestroy")
                                call.replace(rep)
                                rep.addArgument(a0)
                                rep.addArgument(a1)
                                rep.addArgument(a2)
                            }
                        }
                    }
                }
                "setMovementVector" -> if (call.arguments.size == 3 && scope != null &&
                    (exprIsSubtype(scope, SQUID_OLD) || exprIsSubtype(scope, SQUID_NEW))
                ) {
                    bridgeUsed = true
                    squidMovementUsed = true
                    registerSquidAccessor()
                    actions += {
                        if (call.parentNode.isPresent && call.arguments.size == 3) {
                            val liveScope = call.scope.get()
                            val a0 = call.getArgument(0)
                            val a1 = call.getArgument(1)
                            val a2 = call.getArgument(2)
                            val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "setSquidMovementVector")
                            call.replace(rep)
                            rep.addArgument(liveScope)
                            rep.addArgument(a0)
                            rep.addArgument(a1)
                            rep.addArgument(a2)
                        }
                    }
                }
                "hasPostProcess" -> if (call.arguments.size == 1 && scope != null && exprTypeFqn(scope) == BLOCK_PROPERTIES) {
                    actions += {
                        if (call.parentNode.isPresent && call.arguments.size == 1) {
                            val pred = call.getArgument(0)
                            call.setName("postProcess")
                            call.setArgument(
                                0,
                                StaticJavaParser.parseExpression(
                                    "(modporterState, modporterLevel, modporterPos) -> ((net.minecraft.world.level.block.state.BlockBehaviour.StatePredicate) ($pred)).test(modporterState, modporterLevel, modporterPos) ? modporterPos : null"
                                )
                            )
                        }
                    }
                }
                "of" -> if (call.arguments.size == 1 && scope != null &&
                    scope.toString() in setOf("Ingredient", INGREDIENT) &&
                    exprTypeFqn(call.getArgument(0)) == TAG_KEY
                ) {
                    tagIngredientCandidates.getOrPut(unit) { mutableListOf() } += call
                }
                "interactOn" -> if (call.arguments.size == 2 && scope != null && exprIsSubtype(scope, PLAYER)) {
                    actions += {
                        if (call.parentNode.isPresent && call.arguments.size == 2) {
                            call.addArgument(StaticJavaParser.parseExpression<Expression>("net.minecraft.world.phys.Vec3.ZERO"))
                        }
                    }
                }
            }
        }

        return actions
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        // Catch super.lerpMotion(x, y, z) synthesized late (e.g. by @OnlyIn(Dist.CLIENT) client-boundary extraction).
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "lerpMotion" && call.arguments.size == 3 && call.scope.orElse(null) is SuperExpr) {
                lateEditedUnits += unit
                actions += {
                    if (call.parentNode.isPresent && call.arguments.size == 3) {
                        val a0 = call.getArgument(0)
                        val a1 = call.getArgument(1)
                        val a2 = call.getArgument(2)
                        val vec = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.phys.Vec3"),
                            NodeList()
                        )
                        call.setArguments(NodeList<Expression>(vec))
                        vec.addArgument(a0)
                        vec.addArgument(a1)
                        vec.addArgument(a2)
                    }
                }
            }
        }
        for (call in nearbyCandidates[unit].orEmpty()) {
            if (!call.parentNode.isPresent || call.nameAsString != "getNearbyEntities" || call.arguments.size != 4) continue
            val sc = call.scope.orElse(null) ?: continue
            val scStr = sc.toString()
            if (scStr.contains("LegacyNearbyEntities") || scStr.contains("LegacyEntityWorldBridge")) continue
            bridgeUsed = true
            lateEditedUnits += unit
            actions += {
                if (call.parentNode.isPresent && call.arguments.size == 4) {
                    val liveScope = call.scope.get()
                    val args = call.arguments.toList()
                    val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "getNearbyEntities")
                    call.replace(rep)
                    rep.addArgument(liveScope)
                    args.forEach { rep.addArgument(it) }
                }
            }
        }
        for (call in tagIngredientCandidates[unit].orEmpty()) {
            if (!call.parentNode.isPresent || call.nameAsString != "of" || call.arguments.size != 1) continue
            val scStr = call.scope.orElse(null)?.toString() ?: continue
            if (scStr != "Ingredient" && scStr != INGREDIENT) continue
            val argStr = call.getArgument(0).toString()
            if (argStr.contains("getOrThrow") || argStr.contains("HolderSet") || argStr.contains("getOrCreateTag") || argStr.contains("LegacyIngredientTag")) continue
            bridgeUsed = true
            lateEditedUnits += unit
            actions += {
                if (call.parentNode.isPresent && call.arguments.size == 1) {
                    val liveTag = call.getArgument(0)
                    val rep = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "ingredientOf")
                    call.replace(rep)
                    rep.addArgument(liveTag)
                }
            }
        }
        return actions
    }

    private fun registerSquidAccessor() {
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacySquidMovementAccessor",
                source = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.minecraft.world.entity.animal.squid.Squid;
                    import net.minecraft.world.phys.Vec3;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;

                    @Mixin(Squid.class)
                    public interface LegacySquidMovementAccessor {
                        @Accessor("movementVector")
                        void modporter${'$'}setMovementVector(Vec3 movementVector);
                    }
                """.trimIndent() + "\n",
                target = SQUID_NEW,
                targetSource = "net/minecraft/world/entity/animal/squid/Squid.java",
                targetSourceSha256 = SQUID_TARGET_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy squid movement vector"
            )
        )
    }

    fun generated(): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        val compatDir = project.resolve("src/main/java/${compatPkg.replace('.', '/')}")
        if (followBoatUsed) {
            val tpl = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFollowBoatGoal.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", compatPkg)
            out[compatDir.resolve("LegacyFollowBoatGoal.java")] = tpl
        }
        if (bridgeUsed) {
            val squidBlock = if (squidMovementUsed) {
                val mixinPkg = mixins.packageName(project)
                """
                    public static void setSquidMovementVector(net.minecraft.world.entity.animal.squid.Squid squid, float tx, float ty, float tz) {
                        if (squid != null) {
                            (($mixinPkg.LegacySquidMovementAccessor) (Object) squid).modporter${'$'}setMovementVector(new net.minecraft.world.phys.Vec3(tx, ty, tz));
                        }
                    }
                """.trimIndent().prependIndent("    ")
            } else {
                ""
            }
            out[compatDir.resolve("LegacyEntityWorldBridge.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                import com.mojang.datafixers.util.Either;
                import java.util.Collections;
                import java.util.List;
                import java.util.Optional;
                import net.minecraft.core.BlockPos;
                import net.minecraft.core.Holder;
                import net.minecraft.core.HolderOwner;
                import net.minecraft.core.HolderSet;
                import net.minecraft.core.registries.BuiltInRegistries;
                import net.minecraft.server.level.ServerLevel;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.NeutralMob;
                import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.crafting.Ingredient;
                import net.minecraft.world.level.EntityGetter;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.phys.AABB;
                import net.neoforged.neoforge.common.CommonHooks;
                import org.jspecify.annotations.Nullable;

                /** 1.21.1 entity, targeting, anger, and lazy tag-ingredient compatibility helpers on 26.1.2. */
                public final class LegacyEntityWorldBridge {
                    private LegacyEntityWorldBridge() {}

                    public static Iterable<ItemStack> getHandSlots(LivingEntity entity) {
                        return List.of(entity.getMainHandItem(), entity.getOffhandItem());
                    }

                    public static int getRemainingPersistentAngerTime(NeutralMob mob) {
                        if (mob instanceof Entity entity) {
                            long endTime = mob.getPersistentAngerEndTime();
                            if (endTime > 0L) {
                                return (int) Math.max(0L, endTime - entity.level().getGameTime());
                            }
                        }
                        return 0;
                    }

                    public static void setRemainingPersistentAngerTime(NeutralMob mob, int ticks) {
                        if (ticks <= 0) {
                            mob.setPersistentAngerEndTime(NeutralMob.NO_ANGER_END_TIME);
                        } else {
                            mob.setTimeToRemainAngry(ticks);
                        }
                    }

                    public static boolean testTargeting(
                        TargetingConditions conditions,
                        @Nullable LivingEntity attacker,
                        LivingEntity target
                    ) {
                        LivingEntity context = attacker != null ? attacker : target;
                        return context != null
                            && context.level() instanceof ServerLevel serverLevel
                            && conditions.test(serverLevel, attacker, target);
                    }

                    public static <T extends LivingEntity> List<T> getNearbyEntities(
                        EntityGetter world,
                        Class<T> type,
                        TargetingConditions conditions,
                        LivingEntity origin,
                        AABB bounds
                    ) {
                        if (world instanceof ServerLevel serverLevel) {
                            return serverLevel.getNearbyEntities(type, conditions, origin, bounds);
                        }
                        return Collections.emptyList();
                    }

                    public static boolean canEntityDestroy(Level level, BlockPos pos, LivingEntity entity) {
                        return level instanceof ServerLevel serverLevel && CommonHooks.canEntityDestroy(serverLevel, pos, entity);
                    }

                    public static Ingredient ingredientOf(TagKey<Item> tag) {
                        return Ingredient.of(new HolderSet.ListBacked<Item>() {
                            @Override
                            protected List<Holder<Item>> contents() {
                                try {
                                    return BuiltInRegistries.ITEM.get(tag)
                                        .map(named -> named.stream().toList())
                                        .orElse(List.of());
                                } catch (IllegalStateException unbound) {
                                    return List.of();
                                }
                            }

                            @Override
                            public boolean isBound() {
                                try {
                                    return BuiltInRegistries.ITEM.get(tag).map(HolderSet::isBound).orElse(false);
                                } catch (IllegalStateException unbound) {
                                    return false;
                                }
                            }

                            @Override
                            public Either<TagKey<Item>, List<Holder<Item>>> unwrap() {
                                return Either.left(tag);
                            }

                            @Override
                            public Optional<TagKey<Item>> unwrapKey() {
                                return Optional.of(tag);
                            }

                            @Override
                            public boolean contains(Holder<Item> value) {
                                return value.is(tag);
                            }

                            @Override
                            public boolean canSerializeIn(HolderOwner<Item> owner) {
                                return BuiltInRegistries.ITEM.canSerializeIn(owner);
                            }

                            @Override
                            public boolean isImmediatelyResolvable() {
                                return false;
                            }
                        });
                    }
                $squidBlock
                }
            """.trimIndent() + "\n"
        }
        return out
    }

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val MOB = "net.minecraft.world.entity.Mob"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val LEASHABLE = "net.minecraft.world.entity.Leashable"
        private const val NEUTRAL_MOB = "net.minecraft.world.entity.NeutralMob"
        private const val TARGETING_CONDITIONS = "net.minecraft.world.entity.ai.targeting.TargetingConditions"
        private const val ENTITY_GETTER = "net.minecraft.world.level.EntityGetter"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val COMMON_HOOKS = "net.neoforged.neoforge.common.CommonHooks"
        private const val PATH_NAVIGATION = "net.minecraft.world.entity.ai.navigation.PathNavigation"
        private const val FOLLOW_BOAT_GOAL = "net.minecraft.world.entity.ai.goal.FollowBoatGoal"
        private const val SQUID_OLD = "net.minecraft.world.entity.animal.Squid"
        private const val SQUID_NEW = "net.minecraft.world.entity.animal.squid.Squid"
        private const val LIQUID_BLOCK = "net.minecraft.world.level.block.LiquidBlock"
        private const val BLOCK_PROPERTIES = "net.minecraft.world.level.block.state.BlockBehaviour.Properties"
        private const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        private const val TAG_KEY = "net.minecraft.tags.TagKey"
        private const val BUCKET_ITEM = "net.minecraft.world.item.BucketItem"
        private const val DISPENSIBLE_CONTAINER_ITEM = "net.minecraft.world.item.DispensibleContainerItem"
        private const val SQUID_TARGET_SHA256 = "e5265b0d6c5c79df2472df5c96e8f15846add2c34b11b131abe0371d21038c1f"

        private val CONCRETE_PATH_NAVIGATIONS = setOf(
            "net.minecraft.world.entity.ai.navigation.GroundPathNavigation",
            "net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation",
            "net.minecraft.world.entity.ai.navigation.FlyingPathNavigation",
            "net.minecraft.world.entity.ai.navigation.WallClimberNavigation",
            "net.minecraft.world.entity.ai.navigation.AmphibiousPathNavigation"
        )

        val names = listOf(
            "lerpMotion", "awardKillScore", "shouldDropLoot", "dropFromLootTable",
            "dropEquipment", "dropExperience", "pickUpItem", "lastHurtByPlayerTime",
            "getEquipmentDropChance", "getArmorSlots", "getLeashOffset", "getHandSlots",
            "rotOffs", "getRemainingPersistentAngerTime", "setRemainingPersistentAngerTime",
            "TargetingConditions", "getNearbyEntities", "canEntityDestroy",
            "PathNavigation", "FollowBoatGoal", "setMovementVector",
            "STABLE_SHAPE", "hasPostProcess", "interactOn",
            "DispensibleContainerItem", "emptyContents", "checkExtraContent"
        )
    }
}
