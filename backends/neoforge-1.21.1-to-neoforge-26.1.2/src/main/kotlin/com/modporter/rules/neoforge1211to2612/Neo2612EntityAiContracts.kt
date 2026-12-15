package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Source-bound 1.21.1 entity AI contracts whose 26.1.2 descriptors or public entry points changed.
 *
 * Predicate arguments are retained as their original AST nodes and target-typed as Predicate<LivingEntity> by a
 * generated adapter. A bound method-reference receiver is therefore captured once at the same source evaluation point,
 * null remains null, and the old predicate body still executes once for each target test. Flying navigation's removed
 * setter is transported through the exact target PathNavigation#nodeEvaluator field; a static helper keeps Java's
 * receiver-then-argument evaluation and null timing. isControlledByLocalInstance is not renamed: the generated helper
 * evaluates the old controlling-player branch before entering a nested receiver-identity scope around the original virtual
 * Entity#isEffectiveAi() dispatch. Hash-bound Entity and Player HEAD mixins restore only the old native authority slots while
 * that receiver is scoped; project overrides, their super calls, and native Mob/ArmorStand overrides retain virtual dispatch.
 *
 * Every declaration, call, method reference, generated-name collision, and legacy descriptor is validated before the
 * first action or generated mixin is committed. Unsupported overrides and method references fail closed.
 */
internal class Neo2612EntityAiContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private data class PredicateArgument(val unit: CompilationUnit, val owner: Node, val index: Int, val expression: Expression)
    private data class TargetConditionsAssignment(val unit: CompilationUnit, val assign: AssignExpr, val rootCall: MethodCallExpr)
    private data class ReceiverCall(val unit: CompilationUnit, val call: MethodCallExpr)
    private data class LocalControlOverride(
        val unit: CompilationUnit,
        val type: ClassOrInterfaceDeclaration,
        val method: MethodDeclaration,
        val guard: Expression? = null,
        val mobFallback: MethodCallExpr? = null
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val used = linkedSetOf<String>()
    private val localControlOverrides = mutableListOf<LocalControlOverride>()
    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entityai" }
    private val predicateHelper by lazy { "$helperPackage.LegacyTargetSelectors" }
    private val navigationHelper by lazy { "$helperPackage.LegacyFlyingNavigation" }
    private val authorityHelper by lazy { "$helperPackage.LegacyEntityAuthority" }
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> runCatching { declaration.resolve().qualifiedName }.getOrNull() }
        .toSet()

    init {
        val predicates = mutableListOf<PredicateArgument>()
        val targetAssignments = mutableListOf<TargetConditionsAssignment>()
        val navigation = mutableListOf<ReceiverCall>()
        val authority = mutableListOf<ReceiverCall>()

        validateDeclarations()
        validateMethodReferences()
        scanPredicateConstructors(predicates, targetAssignments)
        scanCalls(predicates, navigation, authority)
        bindMobHooks()
        bindNearbyQueries()
        val mobTravel = localControlOverrides.any { it.mobFallback != null }
        val needsAuthorityBridge = authority.isNotEmpty() || mobTravel || localControlOverrides.any { it.guard != null }

        if (predicates.isNotEmpty()) {
            requireLegacyType(TARGETING_CONDITIONS, "predicate-selector owner")
            requireLegacyType(NEAREST_TARGET_GOAL, "predicate-selector constructor owner")
            requireGeneratedName(predicateHelper, "predicate-selector helper")
            template("LegacyTargetSelectors")
        }
        if (navigation.isNotEmpty()) {
            requireLegacyType(FLYING_NAVIGATION, "flying-navigation owner")
            requireLegacyType(PATH_NAVIGATION, "flying-navigation field owner")
            requireGeneratedName(navigationHelper, "flying-navigation helper")
            template("LegacyFlyingNavigation")
            template("LegacyPathNavigationNodeEvaluatorAccessor")
        }
        if (needsAuthorityBridge) {
            requireLegacyType(ENTITY, "entity-authority owner")
            requireLegacyType(PLAYER, "entity-authority player owner")
            requireGeneratedName(authorityHelper, "entity-authority helper")
            template("LegacyEntityAuthority")
            template("LegacyEntityAuthorityEntityMixin")
            template("LegacyEntityAuthorityPlayerMixin")
            if (mobTravel) template("LegacyMobControlTravelMixin")
        }

        val accessor = if (navigation.isEmpty()) null else mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name = "LegacyPathNavigationNodeEvaluatorAccessor",
            source = template("LegacyPathNavigationNodeEvaluatorAccessor"),
            target = PATH_NAVIGATION,
            targetSource = "net/minecraft/world/entity/ai/navigation/PathNavigation.java",
            targetSourceSha256 = TARGET_PATH_NAVIGATION_SHA256,
            family = FAMILY_NAVIGATION
        ))
        if (needsAuthorityBridge) {
            val entityMixin = template("LegacyEntityAuthorityEntityMixin").replace("@AUTHORITY@", authorityHelper)
            val playerMixin = template("LegacyEntityAuthorityPlayerMixin").replace("@AUTHORITY@", authorityHelper)
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityAuthorityEntityMixin",
                source = entityMixin,
                target = ENTITY,
                targetSource = "net/minecraft/world/entity/Entity.java",
                targetSourceSha256 = TARGET_ENTITY_SHA256,
                family = FAMILY_AUTHORITY
            ))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityAuthorityPlayerMixin",
                source = playerMixin,
                target = PLAYER,
                targetSource = "net/minecraft/world/entity/player/Player.java",
                targetSourceSha256 = TARGET_PLAYER_SHA256,
                family = FAMILY_AUTHORITY
            ))
        }
        if (mobTravel) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyMobControlTravelMixin",
                source = template("LegacyMobControlTravelMixin").replace("@AUTHORITY@", authorityHelper),
                target = "net.minecraft.world.entity.LivingEntity",
                targetSource = "net/minecraft/world/entity/LivingEntity.java",
                targetSourceSha256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357",
                family = FAMILY_AUTHORITY
            ))
        }

        predicates.forEach { candidate ->
            add(candidate.unit) { wrapPredicate(candidate.owner, candidate.index, candidate.expression) }
        }
        targetAssignments.forEach { candidate ->
            add(candidate.unit) {
                candidate.rootCall.replace(StaticJavaParser.parseExpression("this.targetConditions"))
                val mutatedChain = candidate.assign.value
                mutatedChain.setParentNode(null)
                candidate.assign.replace(mutatedChain)
            }
        }
        navigation.forEach { candidate ->
            add(candidate.unit) { redirect(candidate.call, navigationHelper, "setCanPassDoors") }
        }
        authority.forEach { candidate ->
            add(candidate.unit) { redirect(candidate.call, authorityHelper, "isControlledByLocalInstance") }
        }
        localControlOverrides.forEach { candidate ->
            add(candidate.unit) { transportLocalControlOverride(candidate, needsAuthorityBridge) }
        }
        if (predicates.isNotEmpty()) used += FAMILY_PREDICATE
        if (navigation.isNotEmpty()) {
            checkNotNull(accessor)
            used += FAMILY_NAVIGATION
        }
        if (needsAuthorityBridge) used += FAMILY_AUTHORITY
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    fun generated(): Map<Path, String> = buildMap {
        if (FAMILY_NEARBY in used) {
            put(sourcePath("$helperPackage.LegacyNearbyEntities"), template("LegacyNearbyEntities").replace("@PACKAGE@", helperPackage))
        }
        if (FAMILY_TYPE_FILTER in used) {
            put(sourcePath("$helperPackage.LegacyMobTypeFilter"), template("LegacyMobTypeFilter").replace("@PACKAGE@", helperPackage))
        }
        if (FAMILY_PREDICATE in used) put(
            sourcePath(predicateHelper),
            template("LegacyTargetSelectors").replace("@PACKAGE@", predicateHelper.substringBeforeLast('.'))
        )
        if (FAMILY_NAVIGATION in used) {
            val accessor = mixins.packageName(project) + ".LegacyPathNavigationNodeEvaluatorAccessor"
            put(
                sourcePath(navigationHelper),
                template("LegacyFlyingNavigation")
                    .replace("@PACKAGE@", navigationHelper.substringBeforeLast('.'))
                    .replace("@ACCESSOR@", accessor)
            )
        }
        if (FAMILY_AUTHORITY in used) {
            val hasMobOverride = localControlOverrides.any { it.mobFallback != null }
            val hasCustomOverride = hasMobOverride || localControlOverrides.any { it.guard != null }
            val overrideInterface = buildString {
                if (hasCustomOverride) append("\n    public interface Override {\n        boolean modporter\$isControlledByLocalInstance();\n    }\n")
                if (hasMobOverride) append("\n    public interface LegacyMobTravel extends Override {}\n")
            }
            val overrideBranch = if (hasCustomOverride) {
                "\n        if (entity instanceof Override custom) {\n            return custom.modporter\$isControlledByLocalInstance();\n        }"
            } else ""
            put(
                sourcePath(authorityHelper),
                template("LegacyEntityAuthority")
                    .replace("@PACKAGE@", authorityHelper.substringBeforeLast('.'))
                    .replace("@OVERRIDE_INTERFACE@", overrideInterface)
                    .replace("@OVERRIDE_BRANCH@", overrideBranch)
            )
        }
    }

    fun notes(): List<ReportNote> = buildList {
        if (FAMILY_NEARBY in used) add(ReportNote("Nearby entity queries",
            "The server uses ServerLevel.getNearbyEntities. An unrestricted noncombat selector on a client level " +
                "filters an ordered entity snapshot with the original self and visibility checks."))
        if (FAMILY_TYPE_FILTER in used) add(ReportNote("Entity target checks",
            "1.21.1 tested canAttack and canAttackType in sequence. 26.1.2 tests canAttack once. " +
                "The migrated override runs the living eligibility check before its own type predicate. " +
                "Direct type queries retain the project's dispatch and the vanilla type rules."))
        if (FAMILY_SUN in used) add(ReportNote("Entity daylight checks",
            "Mob.isSunBurnTick is private in 26.1.2. The generated invoker uses that native check, including the dimension's MONSTERS_BURN attribute."))
        if (FAMILY_ANIMAL_ATTRIBUTES in used) add(ReportNote(
            "Animal attributes",
            "The native Animal attribute factory retains the Mob defaults and supplies the 10-block temptation range " +
                "read by 26.1.2 TemptGoal. Authored attribute overrides follow it in their original order."
        ))
        if (FAMILY_PREDICATE in used) add(ReportNote(
            "Entity AI predicate selectors",
            "1.21.1 Predicate<LivingEntity> arguments are retained and adapted once to 26.1.2 TargetingConditions.Selector; " +
                "bound receiver capture, null, stateful predicate execution, and Java argument order remain source-bound."
        ))
        if (FAMILY_NAVIGATION in used) add(ReportNote(
            "Flying navigation door contract",
            "Removed FlyingPathNavigation#setCanPassDoors calls retain receiver/argument order and true/false behavior through " +
                "the 26.1.2 PathNavigation#nodeEvaluator field (minecraft-patched source sha256 $TARGET_PATH_NAVIGATION_SHA256)."
        ))
        if (FAMILY_AUTHORITY in used) add(ReportNote(
            "Legacy entity control authority",
            "Removed Entity#isControlledByLocalInstance calls execute the 1.21.1 controlling Player#isLocalPlayer branch before a " +
                "nested receiver-identity scope around virtual Entity#isEffectiveAi. An old-SDK declaration scan found exactly the " +
                "Entity default plus Mob(no-AI), ArmorStand(hasPhysics), and client LocalPlayer(always true) overrides. 26.1.2 " +
                "additionally declares Player and target-only Mannequin overrides; scoped HEAD mixins restore the changed Entity and " +
                "Player native slots (Entity sha256 $TARGET_ENTITY_SHA256, Player sha256 " +
                "$TARGET_PLAYER_SHA256) while retaining project overrides/super dispatch and native Mob/ArmorStand behavior. This is " +
                "not a public rename or normal-tick approximation; native mixin weaving remains a separate runtime gate."
        ))
        if (localControlOverrides.any { it.guard == null && it.mobFallback == null }) add(ReportNote(
            "Project entity local control",
            "The constant-true legacy override keeps its source entry point. The target client authority hook calls it for packet and motion handling. " +
                "The inherited null controlling passenger leaves server authority with the server. The legacy effective-AI default remains server-only."
        ))
        if (localControlOverrides.any { it.mobFallback != null }) add(ReportNote(
            "Project Mob control and travel",
            "Keeps source local-control overrides and their native Mob fallback. The target side hooks consult the source " +
                "override, while the original Mob effective-AI result stays separate. The LivingEntity mixin restores " +
                "source travel dispatch and the native travel guard for participating classes."
        ))
    }

    private fun validateDeclarations() {
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val resolvedOwner = runCatching { owner.resolve() }.getOrNull() ?: continue
            when {
                method.nameAsString == "setCanPassDoors" && method.parameters.size == 1 &&
                    inherits(resolvedOwner, FLYING_NAVIGATION) && method.parameters.single().type.resolve().describe() == "boolean" ->
                    refuse("Project FlyingPathNavigation#setCanPassDoors overrides need a separate target hook", method)
                method.nameAsString == "isControlledByLocalInstance" && method.parameters.isEmpty() && inherits(resolvedOwner, ENTITY) -> {
                    val always = supportsAlwaysLocalControl(owner, method, resolvedOwner)
                    val guard = if (always) null else guardedSuperLocalControl(owner, method, resolvedOwner)
                    val mobFallback = if (!always && guard == null) mobControlFallback(owner, method, resolvedOwner) else null
                    require(always || guard != null || mobFallback != null) {
                        "Project Entity#isControlledByLocalInstance override needs a separate target authority bridge: ${resolvedOwner.qualifiedName}"
                    }
                    localControlOverrides += LocalControlOverride(unit, owner, method, guard, mobFallback)
                }
                method.nameAsString == "selector" && method.parameters.size == 1 &&
                    inherits(resolvedOwner, TARGETING_CONDITIONS) && isPredicate(method.parameters.single().type.resolve()) ->
                    refuse("Project TargetingConditions#selector(Predicate) overrides need a separate descriptor bridge", method)
            }
        }
    }

    /** A plain Entity with the native null controlling passenger keeps its old, constant client authority. */
    private fun supportsAlwaysLocalControl(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration,
                                           resolvedOwner: ResolvedReferenceTypeDeclaration): Boolean {
        val body = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val result = body.expression.orElse(null) as? BooleanLiteralExpr ?: return false
        if (!result.value || !method.isPublic || method.isStatic || !method.type.isPrimitiveType || method.type.asString() != "boolean") return false
        val hooks = setOf("getControllingPassenger", "isEffectiveAi", "isClientAuthoritative", "isLocalClientAuthoritative",
            "isLocalInstanceAuthoritative", "canSimulateMovement", "isControlledByLocalInstance")
        if (owner.methods.any { it !== method && it.nameAsString in hooks && it.parameters.isEmpty() }) return false
        val nativeHierarchy = types.solveType(ENTITY).allAncestors.map { it.qualifiedName }.toSet() + ENTITY
        val intermediates = resolvedOwner.allAncestors.map { it.typeDeclaration.orElse(null) ?: return false }
            .filter { !it.isInterface && it.qualifiedName !in nativeHierarchy }
        if (intermediates.any { ancestor -> ancestor.qualifiedName !in sourceTypes ||
                ancestor.declaredMethods.any { it.name in hooks && it.numberOfParams == 0 }
            }) return false
        return units.none { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration ->
            declaration !== owner && declaration.extendedTypes.isNotEmpty() &&
                runCatching { inherits(declaration.resolve(), resolvedOwner.qualifiedName) }
                    .getOrElse { declaration.extendedTypes.any { it.nameAsString == owner.nameAsString } }
        } }
    }

    private fun guardedSuperLocalControl(
        owner: ClassOrInterfaceDeclaration,
        method: MethodDeclaration,
        resolvedOwner: ResolvedReferenceTypeDeclaration
    ): Expression? {
        if (!method.isPublic || method.isStatic || !method.type.isPrimitiveType || method.type.asString() != "boolean") return null
        val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val bin = ret.expression.orElse(null) as? com.github.javaparser.ast.expr.BinaryExpr ?: return null
        if (bin.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.AND) return null
        fun isSuperControl(e: Expression): Boolean {
            val call = e as? MethodCallExpr ?: return false
            return call.scope.orElse(null) is SuperExpr && call.nameAsString == "isControlledByLocalInstance" && call.arguments.isEmpty()
        }
        val guard = when {
            isSuperControl(bin.left) -> bin.right
            isSuperControl(bin.right) -> bin.left
            else -> return null
        }
        val hooks = setOf("getControllingPassenger", "isEffectiveAi", "isClientAuthoritative", "isLocalClientAuthoritative",
            "isLocalInstanceAuthoritative", "canSimulateMovement", "isControlledByLocalInstance")
        if (guard.findAll(SuperExpr::class.java).isNotEmpty()) return null
        if (guard.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).isNotEmpty()) return null
        if (guard.findAll(MethodCallExpr::class.java).any { it.nameAsString in hooks }) return null
        if (owner.methods.any { it !== method && it.nameAsString in hooks && it.parameters.isEmpty() }) return null
        val nativeHierarchy = types.solveType(ENTITY).allAncestors.map { it.qualifiedName }.toSet() + ENTITY
        val intermediates = resolvedOwner.allAncestors.map { it.typeDeclaration.orElse(null) ?: return null }
            .filter { !it.isInterface && it.qualifiedName !in nativeHierarchy }
        if (intermediates.any { ancestor ->
                !ancestor.qualifiedName.startsWith("net.minecraft.") &&
                    (ancestor.qualifiedName !in sourceTypes || ancestor.declaredMethods.any { it.name in hooks && it.numberOfParams == 0 })
            }) return null
        val noSubclasses = units.none { u ->
            u.findAll(ClassOrInterfaceDeclaration::class.java).any { decl ->
                decl !== owner && decl.extendedTypes.isNotEmpty() &&
                    runCatching { inherits(decl.resolve(), resolvedOwner.qualifiedName) }
                        .getOrElse { decl.extendedTypes.any { it.nameAsString == owner.nameAsString } }
            }
        }
        return if (noSubclasses) guard else null
    }

    /**
     * A direct Mob subclass can retain its complete method body and substitute the inherited Entity implementation
     * at an exact super call. Keep that separate from the 26.1.2 movement/packet authority hooks. The target travel
     * gates are restored only for classes admitted here, while the source Mob effective-AI test stays intact.
     */
    private fun mobControlFallback(
        owner: ClassOrInterfaceDeclaration,
        method: MethodDeclaration,
        resolvedOwner: ResolvedReferenceTypeDeclaration
    ): MethodCallExpr? {
        if (!method.isPublic || method.isStatic || !method.type.isPrimitiveType || method.type.asString() != "boolean") return null
        val parent = owner.extendedTypes.singleOrNull() ?: return null
        if (runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull() != "net.minecraft.world.entity.Mob") return null
        val generatedHooks = setOf("isEffectiveAi", "isClientAuthoritative", "isLocalClientAuthoritative",
            "isLocalInstanceAuthoritative", "canSimulateMovement", "modporter\$isControlledByLocalInstance", "modporter\$legacyMobControl")
        if (owner.methods.any { it.nameAsString in generatedHooks && it.parameters.isEmpty() }) return null
        if (units.any { unit -> unit.findFirst(ClassOrInterfaceDeclaration::class.java) { declaration ->
            declaration !== owner && declaration.extendedTypes.isNotEmpty() &&
                runCatching { inherits(declaration.resolve(), resolvedOwner.qualifiedName) }
                    .getOrElse { declaration.extendedTypes.any { it.nameAsString == owner.nameAsString } }
        }.isPresent }) return null
        val body = method.body.orElse(null) ?: return null
        val tail = body.statements.lastOrNull() as? ReturnStmt ?: return null
        val fallback = tail.expression.orElse(null) as? MethodCallExpr ?: return null
        val scope = fallback.scope.orElse(null) as? SuperExpr ?: return null
        if (scope.typeName.isPresent || fallback.nameAsString != "isControlledByLocalInstance" || !fallback.arguments.isEmpty()) return null
        if (runCatching { legacyMethod(fallback.nameAsString, fallback.resolve()) }.getOrDefault(false)) return fallback
        return null
    }

    private fun transportLocalControlOverride(candidate: LocalControlOverride, needsAuthorityBridge: Boolean) {
        val method = candidate.method
        method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.toList().forEach { it.remove() }
        if (needsAuthorityBridge) {
            val contract = if (candidate.mobFallback != null) "LegacyMobTravel" else "Override"
            candidate.type.addImplementedType("$authorityHelper.$contract")
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean modporter\$isControlledByLocalInstance() { return this.isControlledByLocalInstance(); }"))
        }
        if (candidate.mobFallback != null) {
            check(candidate.mobFallback.replace(MethodCallExpr(ThisExpr(), "modporter\$legacyMobControl")))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private boolean modporter${'$'}legacyMobControl() {
                    net.minecraft.world.entity.Entity passenger = this.getControllingPassenger();
                    if (passenger instanceof net.minecraft.world.entity.player.Player) {
                        return ((net.minecraft.world.entity.player.Player) passenger).isLocalPlayer();
                    }
                    return this.isEffectiveAi();
                }
            """.trimIndent()))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override protected boolean isLocalClientAuthoritative() { return this.isControlledByLocalInstance(); }"))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean isClientAuthoritative() { return this.level().isClientSide() " +
                    "? super.isClientAuthoritative() : !this.isControlledByLocalInstance(); }"))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean isEffectiveAi() { return !this.level().isClientSide() && !this.isNoAi(); }"))
        } else if (candidate.guard == null) {
            // ClientPacketListener and LocalPlayer use isLocalInstanceAuthoritative in 26.1.2 where they asked the
            // source isControlledByLocalInstance. Entity.java:3506-3526 splits that check across client and server.
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override protected boolean isLocalClientAuthoritative() { return this.isControlledByLocalInstance(); }"))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean isEffectiveAi() { return !this.level().isClientSide(); }"))
        } else {
            method.findAll(MethodCallExpr::class.java)
                .filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "isControlledByLocalInstance" && it.arguments.isEmpty() }
                .forEach { call ->
                    call.replace(StaticJavaParser.parseExpression(
                        "(this.level().isClientSide() ? super.isLocalClientAuthoritative() : !super.isClientAuthoritative())"))
                }
            val guardText = candidate.guard.clone().toString()
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override protected boolean isLocalClientAuthoritative() { return super.isLocalClientAuthoritative() && ($guardText); }"))
            candidate.type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean isClientAuthoritative() { return super.isClientAuthoritative() || !($guardText); }"))
        }
    }

    private fun validateMethodReferences() {
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val name = reference.identifier
            if (name !in setOf("selector", "setCanPassDoors", "isControlledByLocalInstance")) continue
            val resolution = runCatching { reference.resolve() }
            if (resolution.isFailure) {
                val relevant = when (name) {
                    "setCanPassDoors" -> isA(reference.scope, FLYING_NAVIGATION)
                    "isControlledByLocalInstance" -> isA(reference.scope, ENTITY)
                    else -> isA(reference.scope, TARGETING_CONDITIONS)
                }
                if (relevant) throw IllegalArgumentException(
                    "Cannot resolve legacy entity AI method reference $reference",
                    resolution.exceptionOrNull()
                )
                continue
            }
            val resolved = resolution.getOrThrow()
            if (legacyMethod(name, resolved)) refuse("Legacy entity AI method references need an explicit capture transport", reference)
        }
    }

    private fun isNeutralMobAngryAtRef(expression: Expression): Boolean {
        val mref = expression as? MethodReferenceExpr ?: return false
        if (mref.identifier != "isAngryAt") return false
        val declaring = runCatching { mref.resolve().declaringType() }.getOrNull()
        return declaring == null || inherits(declaring, "net.minecraft.world.entity.NeutralMob")
    }

    private fun findForCombatRoot(expression: Expression): MethodCallExpr? {
        var current: Expression? = expression
        while (current is MethodCallExpr) {
            val call = current
            if (call.nameAsString == "forCombat" && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null)
                val ownerOk = runCatching { call.resolve().declaringType().qualifiedName == TARGETING_CONDITIONS }.getOrNull()
                    ?: (scope?.toString() in setOf("TargetingConditions", TARGETING_CONDITIONS))
                if (ownerOk) return call
            }
            current = call.scope.orElse(null)
        }
        return null
    }

    private fun scanPredicateConstructors(
        out: MutableList<PredicateArgument>,
        targetAssignments: MutableList<TargetConditionsAssignment>
    ) {
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val ownerResolution = runCatching { creation.type.resolve().asReferenceType().qualifiedName }
            if (ownerResolution.isFailure) {
                if (creation.type.nameAsString == "NearestAttackableTargetGoal") {
                    throw IllegalArgumentException(
                        "Cannot resolve possible legacy NearestAttackableTargetGoal construction $creation",
                        ownerResolution.exceptionOrNull()
                    )
                }
                continue
            }
            val owner = ownerResolution.getOrThrow()
            if (owner != NEAREST_TARGET_GOAL) continue
            val resolved = runCatching { creation.resolve() }.getOrElse { failure ->
                throw IllegalArgumentException("Cannot bind legacy NearestAttackableTargetGoal construction $creation", failure)
            }
            val count = resolved.numberOfParams
            if (count !in setOf(4, 6)) continue
            val last = resolved.getParam(count - 1).type
            if (isSelector(last)) continue
            if (!isPredicate(last)) {
                if (count == 4 && last.describe() == "boolean") continue
                refuse("Unknown NearestAttackableTargetGoal legacy selector descriptor ${last.describe()}", creation)
            }
            val index = count - 1
            if (!isNeutralMobAngryAtRef(creation.arguments[index])) {
                out += PredicateArgument(unit, creation, index, creation.arguments[index])
            }
        }
        for (unit in units) for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsResolved = runCatching { cls.resolve() }.getOrNull() ?: continue
            if (!inherits(clsResolved, NEAREST_TARGET_GOAL)) continue
            for (ctor in cls.constructors) {
                for (inv in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (inv.isThis) continue
                    val resolved = runCatching { inv.resolve() }.getOrNull() ?: continue
                    val count = resolved.numberOfParams
                    if (count !in setOf(4, 6)) continue
                    val last = resolved.getParam(count - 1).type
                    if (isSelector(last)) continue
                    if (!isPredicate(last)) {
                        if (count == 4 && last.describe() == "boolean") continue
                        refuse("Unknown NearestAttackableTargetGoal legacy super selector descriptor ${last.describe()}", inv)
                    }
                    val index = count - 1
                    if (!isNeutralMobAngryAtRef(inv.arguments[index])) {
                        out += PredicateArgument(unit, inv, index, inv.arguments[index])
                    }
                }
                for (assign in ctor.findAll(AssignExpr::class.java)) {
                    if (assign.operator != AssignExpr.Operator.ASSIGN) continue
                    val target = assign.target
                    val isTargetConditions = (target is FieldAccessExpr && target.scope is ThisExpr && target.nameAsString == "targetConditions") ||
                        (target is NameExpr && target.nameAsString == "targetConditions")
                    if (!isTargetConditions) continue
                    val rootCall = findForCombatRoot(assign.value) ?: continue
                    targetAssignments += TargetConditionsAssignment(unit, assign, rootCall)
                }
            }
        }
    }

    /** 1.21.1 TemptGoal used a fixed range of 10. The new Animal factory adds that attribute to the Mob defaults. */
    private fun planAnimalAttributes(unit: CompilationUnit, call: MethodCallExpr) {
        if (call.arguments.isNotEmpty() || call.scope.map { it.toString() }.orElse("") !in setOf("Mob", MOB)) return
        val factory = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return
        val owner = factory.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return
        if (!factory.isStatic || owner.extendedTypes.isEmpty()) return
        val resolved = Neo2612Resolution.method(call, types)
        if (resolved.declaringType().qualifiedName != MOB || !resolved.isStatic ||
            erased(resolved.returnType) != ATTRIBUTE_BUILDER || !inherits(owner.resolve(), ANIMAL)) return
        if (erased(factory.resolve().returnType) != ATTRIBUTE_BUILDER) return
        var expression: Expression = call
        while (true) {
            val step = expression.parentNode.orElse(null) as? MethodCallExpr ?: break
            if (step.scope.orElse(null) !== expression || step.nameAsString != "add") return
            expression = step
        }
        val returned = expression.parentNode.orElse(null) as? ReturnStmt ?: return
        if (returned.expression.orElse(null) !== expression) return
        used += FAMILY_ANIMAL_ATTRIBUTES
        add(unit) {
            call.setScope(StaticJavaParser.parseExpression(ANIMAL))
            call.setName("createAnimalAttributes")
        }
    }

    private fun scanCalls(
        predicates: MutableList<PredicateArgument>,
        navigation: MutableList<ReceiverCall>,
        authority: MutableList<ReceiverCall>
    ) {
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name == "createMobAttributes") {
                planAnimalAttributes(unit, call)
                continue
            }
            if (name !in setOf("selector", "setCanPassDoors", "isControlledByLocalInstance")) continue
            val resolution = runCatching { call.resolve() }
            if (resolution.isFailure) {
                if (possiblyLegacy(call, name)) throw IllegalArgumentException(
                    "Cannot resolve possible legacy entity AI call $call",
                    resolution.exceptionOrNull()
                )
                continue
            }
            val resolved = resolution.getOrThrow()
            when {
                name == "selector" && legacyMethod(name, resolved) -> {
                    require(call.arguments.size == 1) { "Legacy TargetingConditions#selector needs one argument: $call" }
                    if (!isNeutralMobAngryAtRef(call.arguments[0])) {
                        predicates += PredicateArgument(unit, call, 0, call.arguments[0])
                    }
                }
                name == "setCanPassDoors" && legacyMethod(name, resolved) -> {
                    require(call.arguments.size == 1 && resolved.getParam(0).type.describe() == "boolean") {
                        "Legacy FlyingPathNavigation#setCanPassDoors descriptor changed unexpectedly: ${resolved.qualifiedSignature}"
                    }
                    navigation += ReceiverCall(unit, call)
                }
                name == "isControlledByLocalInstance" && legacyMethod(name, resolved) -> {
                    require(call.arguments.isEmpty()) { "Legacy Entity#isControlledByLocalInstance needs no arguments: $call" }
                    if (call.scope.orElse(null) is SuperExpr &&
                        localControlOverrides.any { it.mobFallback === call || it.guard != null && it.method.isAncestorOf(call) }
                    ) {
                        continue
                    }
                    require(call.scope.orElse(null) !is SuperExpr) {
                        "super.isControlledByLocalInstance() has special dispatch and cannot use the virtual helper: $call"
                    }
                    authority += ReceiverCall(unit, call)
                }
            }
        }
    }

    private fun legacyMethod(name: String, method: ResolvedMethodDeclaration): Boolean = when (name) {
        "selector" -> method.declaringType().qualifiedName == TARGETING_CONDITIONS && method.numberOfParams == 1 &&
            isPredicate(method.getParam(0).type)
        "setCanPassDoors" -> method.declaringType().qualifiedName == FLYING_NAVIGATION && method.numberOfParams == 1 &&
            method.getParam(0).type.describe() == "boolean"
        "isControlledByLocalInstance" -> method.declaringType().qualifiedName == ENTITY && method.numberOfParams == 0
        else -> false
    }

    private fun possiblyLegacy(call: MethodCallExpr, name: String): Boolean {
        val scope = call.scope.orElse(null)
        return when (name) {
            "selector" -> scope != null && isA(scope, TARGETING_CONDITIONS)
            "setCanPassDoors" -> scope != null && isA(scope, FLYING_NAVIGATION)
            "isControlledByLocalInstance" -> scope?.let { isA(it, ENTITY) }
                ?: call.findAncestor(ClassOrInterfaceDeclaration::class.java).map { owner ->
                    runCatching { inherits(owner.resolve(), ENTITY) }.getOrDefault(false)
                }.orElse(false)
            else -> false
        }
    }

    private fun wrapPredicate(owner: Node, index: Int, original: Expression) {
        val arguments = when (owner) {
            is ObjectCreationExpr -> owner.arguments
            is MethodCallExpr -> owner.arguments
            is ExplicitConstructorInvocationStmt -> owner.arguments
            else -> error("Unsupported predicate owner ${owner.javaClass.name}")
        }
        require(arguments[index] === original) { "Legacy predicate argument was replaced before entity AI transport: $owner" }
        arguments.removeAt(index)
        val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(predicateHelper), "selector")
        arguments.add(index, wrapper)
        wrapper.addArgument(original)
    }

    /** A plain Level no longer exposes getNearbyEntities. Only a fresh
     * noncombat predicate without a selector, range or line-of-sight test has
     * a level-independent answer on both sides. */
    private fun bindNearbyQueries() {
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getNearbyEntities" || call.arguments.size != 4 || call.scope.isEmpty) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != "net.minecraft.world.level.EntityGetter" ||
                erased(method.getParam(1).type) != TARGETING_CONDITIONS) continue
            val selector = call.getArgument(1) as? NameExpr ?: continue
            val body = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (body.findAll(NameExpr::class.java).count { it.nameAsString == selector.nameAsString } != 1) continue
            val variable = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                .singleOrNull { it.nameAsString == selector.nameAsString } ?: continue
            if (variable.parentNode.orElse(null) !is com.github.javaparser.ast.expr.VariableDeclarationExpr ||
                variable.type.resolve().describe() != TARGETING_CONDITIONS) continue
            var step = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            val options = mutableSetOf<String>()
            while (step.nameAsString in setOf("ignoreLineOfSight", "ignoreInvisibilityTesting") &&
                step.arguments.isEmpty() && options.add(step.nameAsString)) {
                step = step.scope.orElse(null) as? MethodCallExpr ?: break
            }
            if ("ignoreLineOfSight" !in options || step.nameAsString != "forNonCombat" || !step.arguments.isEmpty() ||
                runCatching { Neo2612Resolution.method(step, types).declaringType().qualifiedName }.getOrNull() != TARGETING_CONDITIONS) continue
            val helper = "$helperPackage.LegacyNearbyEntities"
            requireGeneratedName(helper, "noncombat entity lookup")
            used += FAMILY_NEARBY
            add(unit) { redirect(call, helper, "find") }
        }
    }

    private fun bindMobHooks() {
        val declarations = units.flatMap { it.findAll(MethodDeclaration::class.java) }
        val overrides = declarations.filter { method ->
            if (method.nameAsString != "canAttackType" || method.parameters.size != 1 || method.isStatic) return@filter false
            val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return@filter false
            runCatching { method.getParameter(0).type.resolve().erasure().describe() == ENTITY_TYPE &&
                inherits(type.resolve(), MOB) }.getOrDefault(false)
        }
        val owners = overrides.map { it.parentNode.orElseThrow() as ClassOrInterfaceDeclaration }
        for (owner in owners) {
            val base = owner.extendedTypes.singleOrNull()?.let { it.resolve().asReferenceType().qualifiedName }
            require(base in setOf(MOB, "net.minecraft.world.entity.PathfinderMob", "net.minecraft.world.entity.animal.AbstractGolem", IRON_GOLEM) &&
                owner.getMethodsByName("canAttack").none { it.parameters.size == 1 }) {
                "A custom canAttackType override must have a proven living attack predicate: ${owner.nameAsString}"
            }
            val filter = "$helperPackage.LegacyMobTypeFilter"
            requireGeneratedName(filter, "mob type predicate")
            used += FAMILY_TYPE_FILTER
            add(owner.findCompilationUnit().orElseThrow()) {
                owner.addImplementedType(filter)
                owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override public boolean canAttack(net.minecraft.world.entity.LivingEntity target) {
                        return $filter.livingAllows(this, target) && this.canAttackType(target.getType());
                    }
                """.trimIndent()))
            }
        }
        val bound = owners.map { it.resolve().qualifiedName }.toSet()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("canAttackType", "isSunBurnTick")) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = method.declaringType().qualifiedName
            if (call.nameAsString == "isSunBurnTick" && owner == MOB && call.arguments.isEmpty()) {
                require(call.scope.orElse(null) !is SuperExpr && declarations.none { candidate ->
                    candidate.nameAsString == "isSunBurnTick" && candidate.parameters.isEmpty() &&
                        candidate.findAncestor(ClassOrInterfaceDeclaration::class.java).map {
                            runCatching { inherits(it.resolve(), MOB) }.getOrDefault(false)
                        }.orElse(false)
                }) { "A custom daylight override needs virtual dispatch: $call" }
                val accessor = "LegacyMobSunInvoker"
                val qualified = "${mixins.packageName(project)}.$accessor"
                if (used.add(FAMILY_SUN)) {
                    requireGeneratedName(qualified, "mob daylight invoker")
                    mixins.register(project, Neo2612GeneratedMixins.Mixin(
                        accessor, template(accessor), MOB, "net/minecraft/world/entity/Mob.java",
                        "e212c6b65898750bcfbd7dd357b762343fa93b87c01329b8e9ce7296ae22ce56", family = FAMILY_SUN))
                }
                add(unit) {
                    val target = call.scope.orElse(null) ?: ThisExpr()
                    call.setScope(StaticJavaParser.parseExpression("(($qualified) (Object) ($target))"))
                    call.setName("modporter\$sunBurnTick")
                }
            } else if (call.nameAsString == "canAttackType" && call.arguments.size == 1 &&
                method.getParam(0).type.erasure().describe() == ENTITY_TYPE) {
                if (owner in bound) continue
                if (owner !in setOf(MOB, IRON_GOLEM, "net.minecraft.world.entity.LivingEntity",
                        "net.minecraft.world.entity.monster.Phantom", "net.minecraft.world.entity.monster.breeze.Breeze")) continue
                val filter = "$helperPackage.LegacyMobTypeFilter"
                requireGeneratedName(filter, "mob type predicate")
                used += FAMILY_TYPE_FILTER
                if (call.scope.orElse(null) is SuperExpr) {
                    require(call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) in owners) {
                        "A super.canAttackType call needs a bound type override: $call"
                    }
                    add(unit) {
                        call.setScope(StaticJavaParser.parseExpression(filter))
                        call.setName("inherited")
                        call.arguments.addFirst(ThisExpr())
                    }
                } else add(unit) { redirect(call, filter, "test") }
            }
        }
    }

    private fun redirect(call: MethodCallExpr, helper: String, method: String) {
        val receiver = call.scope.orElseGet { ThisExpr() }
        if (call.scope.isPresent) call.removeScope()
        call.setScope(StaticJavaParser.parseExpression(helper))
        call.setName(method)
        call.arguments.addFirst(receiver)
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun requireLegacyType(name: String, purpose: String) {
        require(types.tryToSolveType(name).isSolved) { "Cannot resolve legacy $purpose type $name" }
    }

    private fun requireGeneratedName(name: String, purpose: String) {
        require(name !in sourceTypes) { "Generated $purpose collides with project type $name" }
        val file = sourcePath(name)
        require(!Files.exists(file)) { "Generated $purpose collides with existing source $file" }
    }

    private fun sourcePath(name: String): Path = project.resolve("src/main/java/${name.replace('.', '/')}.java")

    private fun template(name: String): String = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")
    ) { "Missing entity AI template $name" }.bufferedReader().use { it.readText() }

    private fun isPredicate(type: ResolvedType): Boolean = erased(type) == PREDICATE
    private fun isSelector(type: ResolvedType): Boolean = erased(type) == TARGET_SELECTOR

    private fun erased(type: ResolvedType): String? = if (type.isReferenceType) {
        runCatching { type.asReferenceType().qualifiedName }.getOrNull()
    } else null

    private fun isA(expression: Expression, qualified: String): Boolean {
        val type = runCatching { expression.calculateResolvedType() }.getOrNull() ?: return false
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun inherits(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun refuse(message: String, node: Node): Nothing =
        throw IllegalArgumentException("$message: ${node.toString().lineSequence().firstOrNull().orEmpty()}")

    companion object {
        private const val TARGETING_CONDITIONS = "net.minecraft.world.entity.ai.targeting.TargetingConditions"
        private const val TARGET_SELECTOR = "$TARGETING_CONDITIONS.Selector"
        private const val NEAREST_TARGET_GOAL = "net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal"
        private const val FLYING_NAVIGATION = "net.minecraft.world.entity.ai.navigation.FlyingPathNavigation"
        private const val PATH_NAVIGATION = "net.minecraft.world.entity.ai.navigation.PathNavigation"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val MOB = "net.minecraft.world.entity.Mob"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val IRON_GOLEM = "net.minecraft.world.entity.animal.IronGolem"
        private const val FAMILY_TYPE_FILTER = "entity-ai-mob-type-filter"
        private const val FAMILY_SUN = "entity-ai-daylight-hook"
        private const val FAMILY_NEARBY = "entity-ai-nearby-noncombat"
        private const val ANIMAL = "net.minecraft.world.entity.animal.Animal"
        private const val ATTRIBUTE_BUILDER = "net.minecraft.world.entity.ai.attributes.AttributeSupplier.Builder"
        private const val FAMILY_ANIMAL_ATTRIBUTES = "entity-ai-animal-attributes"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val PREDICATE = "java.util.function.Predicate"
        private const val FAMILY_PREDICATE = "entity-ai-predicate-selector"
        private const val FAMILY_NAVIGATION = "entity-ai-flying-door-navigation"
        private const val FAMILY_AUTHORITY = "entity-ai-control-authority"
        private const val TARGET_PATH_NAVIGATION_SHA256 = "841fe99a015939ccc5dc5059e91314a299d249404be510c44cf81ade4e5accfa"
        private const val TARGET_ENTITY_SHA256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd"
        private const val TARGET_PLAYER_SHA256 = "b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef"
        val names = listOf(
            "canAttackType", "isSunBurnTick",
            "getNearbyEntities",
            "createMobAttributes",
            TARGETING_CONDITIONS,
            TARGET_SELECTOR,
            NEAREST_TARGET_GOAL,
            FLYING_NAVIGATION,
            PATH_NAVIGATION,
            ENTITY,
            PLAYER,
            "selector",
            "setCanPassDoors",
            "isControlledByLocalInstance",
            "isEffectiveAi",
            "getControllingPassenger"
        )
    }
}
