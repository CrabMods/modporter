package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Rewrites 1.21.1 MinecraftServer config/permission helpers, LevelData/ServerLevelData/WritableLevelData
 * non-level weather/time/border/spawn accessors, Explosion members, Entity/LivingEntity/Mob/Player removed
 * single-arg/zero-arg methods, MobEffect/MobEffectInstance/Shearable members, and TimeCheck.time(IntRange).
 */
internal class Neo2612LegacyServerAndEntityContracts {
    private val users = mutableSetOf<Path>()

    fun plan(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        claimedWeather: (MethodCallExpr) -> Boolean = { false }
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val helper = helper(project)

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targets: Set<String>): Boolean =
            decl.qualifiedName in targets ||
                runCatching { decl.allAncestors.any { it.qualifiedName in targets } }.getOrDefault(false)

        fun resolvedErasedFqn(expr: Expression): String? = runCatching {
            Neo2612Resolution.erased(expr, types)?.qualifiedName
                ?: Neo2612Resolution.type(expr, types).takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        }.getOrNull()

        fun replaceWithHelper(call: MethodCallExpr, helperMethod: String, args: List<Expression>) {
            users.add(project)
            actions += call to {
                val movedArgs = args.map { arg ->
                    val placeholder = NullLiteralExpr()
                    if (arg.parentNode.isPresent) {
                        arg.replace(placeholder)
                    }
                    arg
                }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), helperMethod)
                movedArgs.forEach { replacement.addArgument(it) }
                check(call.replace(replacement)) { "Failed to replace call with $helperMethod: $call" }
            }
        }

        fun insideEntityDamageMethod(call: MethodCallExpr): Boolean {
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            if (enclosing.nameAsString !in DAMAGE_OVERRIDE_METHODS) return false
            val cls = enclosing.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            val decl = runCatching { cls.resolve() }.getOrNull() ?: return false
            return isSubtype(decl, setOf(ENTITY))
        }

        fun resolveClassExprFqn(clsExpr: ClassExpr): String? {
            if (clsExpr.type.isPrimitiveType) return clsExpr.type.asString()
            runCatching { clsExpr.type.resolve().erasure().describe() }.getOrNull()?.let { return it }
            val cit = clsExpr.type as? ClassOrInterfaceType ?: return null
            val raw = cit.clone().also { it.removeTypeArguments() }.asString()
            if ('.' !in raw) {
                val cu = clsExpr.findCompilationUnit().orElse(unit)
                cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$raw") }
                    ?.let { return it.nameAsString }
            } else {
                val head = raw.substringBefore('.')
                val tail = raw.substringAfter('.')
                val cu = clsExpr.findCompilationUnit().orElse(unit)
                cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$head") }
                    ?.let { return "${it.nameAsString}.$tail" }
            }
            return raw
        }

        val itemEntityMixins = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            val mixinAnn = cls.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return@filter false
            mixinAnn.findAll(ClassExpr::class.java).any { ce -> resolveClassExprFqn(ce) == ITEM_ENTITY }
        }.toSet()
        for (cls in itemEntityMixins) {
            for (method in cls.methods) {
                if (method.isStatic || method.parameters.isNotEmpty() || method.nameAsString != "copy") continue
                if (method.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                val retFqn = runCatching { method.type.resolve().erasure().describe() }.getOrNull()
                if (retFqn != ITEM_ENTITY && method.type.asString().substringAfterLast('.') != "ItemEntity") continue
                users.add(project)
                actions += method to {
                    val replacement = StaticJavaParser.parseBodyDeclaration(
                        "@org.spongepowered.asm.mixin.Unique private net.minecraft.world.entity.item.ItemEntity copy() { return $helper.copyItemEntity((net.minecraft.world.entity.item.ItemEntity) (Object) this); }"
                    )
                    check(method.replace(replacement)) { "Failed to replace @Shadow ItemEntity#copy(): $method" }
                }
            }
        }

        // 3a. Direct `new Explosion(level, entity, x, y, z, size, causesFire, mode)` -> createExplosion(...)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 8 || creation.anonymousClassBody.isPresent) continue
            val createdFqn = runCatching { creation.type.resolve().erasure().describe() }.getOrNull()
                ?: runCatching {
                    val raw = creation.type.clone().also { it.removeTypeArguments() }.asString()
                    if (raw == "Explosion" && unit.imports.any { !it.isStatic && it.nameAsString == EXPLOSION }) EXPLOSION else raw
                }.getOrNull()
            if (createdFqn != EXPLOSION) continue
            val ctorSig = runCatching {
                val resolvedCtor = creation.resolve()
                (0 until resolvedCtor.numberOfParams).map { i -> resolvedCtor.getParam(i).type.erasure().describe() }
            }.getOrNull() ?: listOfNotNull(
                resolvedErasedFqn(creation.getArgument(0)),
                runCatching { Neo2612Resolution.type(creation.getArgument(1), types).erasure().describe() }.getOrNull()
                    ?: if (creation.getArgument(1).isNullLiteralExpr) ENTITY else null,
                "double", "double", "double", "float", "boolean",
                resolvedErasedFqn(creation.getArgument(7))
            ).takeIf { it.size == 8 }
            if (ctorSig == EXPLOSION_CTOR_PARAMS) {
                users.add(project)
                actions += creation to {
                    val movedArgs = creation.arguments.map { arg ->
                        val placeholder = NullLiteralExpr()
                        if (arg.parentNode.isPresent) {
                            arg.replace(placeholder)
                        }
                        arg
                    }
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "createExplosion")
                    movedArgs.forEach { replacement.addArgument(it) }
                    check(creation.replace(replacement)) { "Failed to replace Explosion constructor: $creation" }
                }
            }
        }

        // 3b. @NativeTypeRegistration(value = Explosion.class, constructors = { @NativeConstructor(...) })
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ntrAnn = cls.annotations.firstOrNull { ann ->
                val raw = ann.nameAsString
                raw == NATIVE_TYPE_REGISTRATION ||
                    (raw == "NativeTypeRegistration" &&
                        (runCatching { ann.resolve().qualifiedName }.getOrNull() == NATIVE_TYPE_REGISTRATION ||
                            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == NATIVE_TYPE_REGISTRATION }))
            } as? NormalAnnotationExpr ?: continue
            val valueClass = ntrAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr ?: continue
            if (resolveClassExprFqn(valueClass) != EXPLOSION) continue
            val ctorsPair = ntrAnn.pairs.firstOrNull { it.nameAsString == "constructors" } ?: continue
            val ctorExprs: List<AnnotationExpr> = when (val v = ctorsPair.value) {
                is AnnotationExpr -> listOf(v)
                is ArrayInitializerExpr -> v.values.mapNotNull { it as? AnnotationExpr }
                else -> emptyList()
            }
            val matchedCtors = ctorExprs.filter { nc ->
                val paramsVal = when (nc) {
                    is SingleMemberAnnotationExpr -> nc.memberValue
                    is NormalAnnotationExpr -> nc.pairs.firstOrNull { it.nameAsString == "value" }?.value
                    else -> null
                }
                val paramAnns: List<AnnotationExpr> = when (paramsVal) {
                    is AnnotationExpr -> listOf(paramsVal)
                    is ArrayInitializerExpr -> paramsVal.values.mapNotNull { it as? AnnotationExpr }
                    else -> emptyList()
                }
                val paramTypes = paramAnns.mapNotNull { pa ->
                    val typeExpr = (pa as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "type" }?.value as? ClassExpr
                    typeExpr?.let(::resolveClassExprFqn)
                }
                paramAnns.size == 8 && paramTypes == EXPLOSION_CTOR_PARAMS
            }
            if (matchedCtors.isEmpty()) continue
            val hasZenCode = unit.imports.any { !it.isStatic && it.nameAsString.startsWith("org.openzen.zencode.java.ZenCodeType") } ||
                cls.methods.any { m -> m.annotations.any { "ZenCodeType" in it.nameAsString } }
            val needsFactory = hasZenCode && cls.methods.none { it.isStatic && it.nameAsString == "create" && it.parameters.size == 8 }
            users.add(project)
            actions += ntrAnn to {
                val valNode = ctorsPair.value
                if (valNode is ArrayInitializerExpr) {
                    matchedCtors.forEach { mc -> valNode.values.removeIf { it === mc } }
                    if (valNode.values.isEmpty()) {
                        ntrAnn.pairs.remove(ctorsPair)
                    }
                } else {
                    ntrAnn.pairs.remove(ctorsPair)
                }
                unit.imports.removeIf { imp ->
                    !imp.isStatic && !imp.isAsterisk && imp.nameAsString == NATIVE_CONSTRUCTOR &&
                        unit.findAll(AnnotationExpr::class.java).none { ann ->
                            val raw = ann.nameAsString
                            raw == "NativeConstructor" || raw.endsWith(".NativeConstructor") ||
                                raw.startsWith("NativeConstructor.")
                        }
                }
                if (needsFactory) {
                    val factoryMethod = StaticJavaParser.parseBodyDeclaration(
                        """
                        @org.openzen.zencode.java.ZenCodeType.StaticExpansionMethod
                        public static $EXPLOSION create(
                                net.minecraft.world.level.Level level,
                                net.minecraft.world.entity.@org.openzen.zencode.java.ZenCodeType.Nullable Entity entity,
                                double x,
                                double y,
                                double z,
                                float size,
                                boolean causesFire,
                                $EXPLOSION.BlockInteraction mode) {
                            return $helper.createExplosion(level, entity, x, y, z, size, causesFire, mode);
                        }
                        """.trimIndent()
                    )
                    cls.addMember(factoryMethod)
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val declaring = resolved.declaringType()
            val owner = declaring.qualifiedName
            val receiver = call.scope.orElse(null)

            when (call.nameAsString) {
                // 1. MinecraftServer
                "areNpcsEnabled",
                "isSpawningAnimals",
                "isSpawningMonsters",
                "isPvpAllowed",
                "isFlightAllowed",
                "isCommandBlockEnabled",
                "getOperatorUserPermissionLevel",
                "getSpawnProtectionRadius" -> {
                    if (call.arguments.isEmpty() && receiver != null && receiver !is SuperExpr &&
                        isSubtype(declaring, setOf(MINECRAFT_SERVER))
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver))
                    }
                }
                "setPvpAllowed", "setFlightAllowed", "getSpawnRadius" -> {
                    if (call.arguments.size == 1 && receiver != null && receiver !is SuperExpr &&
                        isSubtype(declaring, setOf(MINECRAFT_SERVER))
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver, call.getArgument(0)))
                    }
                }

                // 2. LevelData / ServerLevelData / WritableLevelData (strictly excludes Level/ServerLevel)
                "getDayTime",
                "getClearWeatherTime",
                "getRainTime",
                "getThunderTime",
                "getWanderingTraderSpawnDelay",
                "getWanderingTraderSpawnChance",
                "getWorldBorder" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        !claimedWeather(call) &&
                        isSubtype(declaring, LEVEL_DATA_TYPES) &&
                        resolvedErasedFqn(receiver) in LEVEL_DATA_TYPES
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver))
                    }
                }
                "setDayTime",
                "setClearWeatherTime",
                "setRainTime",
                "setThunderTime",
                "setWanderingTraderSpawnDelay",
                "setWanderingTraderSpawnChance",
                "setWorldBorder" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        !claimedWeather(call) &&
                        isSubtype(declaring, LEVEL_DATA_TYPES) &&
                        resolvedErasedFqn(receiver) in LEVEL_DATA_TYPES
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver, call.getArgument(0)))
                    }
                }
                "setSpawn" -> {
                    if (call.arguments.size == 2 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, LEVEL_DATA_TYPES) &&
                        resolvedErasedFqn(receiver) in LEVEL_DATA_TYPES
                    ) {
                        replaceWithHelper(call, "setSpawn", listOf(receiver, call.getArgument(0), call.getArgument(1)))
                    }
                }

                // 3. Explosion
                "explode", "getHitPlayers", "getToBlow", "clearToBlow" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        owner == EXPLOSION && resolvedErasedFqn(receiver) == EXPLOSION
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver))
                    }
                }
                "finalizeExplosion" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        owner == EXPLOSION && resolvedErasedFqn(receiver) == EXPLOSION
                    ) {
                        replaceWithHelper(call, "finalizeExplosion", listOf(receiver, call.getArgument(0)))
                    }
                }

                // 4. Entity / LivingEntity / Mob / Player
                "createCommandSourceStack" -> {
                    if (call.arguments.isEmpty() && receiver != null && receiver !is SuperExpr &&
                        isSubtype(declaring, setOf(ENTITY)) &&
                        !isSubtype(declaring, setOf(SERVER_PLAYER, BASE_COMMAND_BLOCK, MINECRAFT_SERVER)) &&
                        resolvedErasedFqn(receiver) !in setOf(SERVER_PLAYER, BASE_COMMAND_BLOCK, MINECRAFT_SERVER)
                    ) {
                        replaceWithHelper(call, "createCommandSourceStack", listOf(receiver))
                    }
                }
                "isInvulnerableTo" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(ENTITY)) &&
                        resolved.getParam(0).type.describe() == DAMAGE_SOURCE &&
                        !insideEntityDamageMethod(call)
                    ) {
                        replaceWithHelper(call, "isInvulnerableTo", listOf(receiver, call.getArgument(0)))
                    }
                }
                "getAllSlots" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr &&
                        isSubtype(declaring, setOf(LIVING_ENTITY)) &&
                        resolvedErasedFqn(receiver) != ARMOR_STAND
                    ) {
                        replaceWithHelper(call, "getAllSlots", listOf(receiver))
                    }
                }
                "canTakeItem" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(LIVING_ENTITY)) &&
                        resolved.getParam(0).type.describe() == ITEM_STACK
                    ) {
                        replaceWithHelper(call, "canTakeItem", listOf(receiver, call.getArgument(0)))
                    }
                }
                "canFireProjectileWeapon" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(MOB))
                    ) {
                        replaceWithHelper(call, "canFireProjectileWeapon", listOf(receiver, call.getArgument(0)))
                    }
                }
                "equipItemIfPossible" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(MOB)) &&
                        resolved.getParam(0).type.describe() == ITEM_STACK
                    ) {
                        replaceWithHelper(call, "equipItemIfPossible", listOf(receiver, call.getArgument(0)))
                    }
                }
                "wantsToPickUp" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(MOB)) &&
                        resolved.getParam(0).type.describe() == ITEM_STACK &&
                        !Neo2612WorldAndUiContracts.ownsGoalWantsToPickUp(call, types)
                    ) {
                        replaceWithHelper(call, "wantsToPickUp", listOf(receiver, call.getArgument(0)))
                    }
                }
                "getShoulderEntityLeft", "getShoulderEntityRight" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(PLAYER)) &&
                        !isSubtype(declaring, setOf(SERVER_PLAYER)) &&
                        resolvedErasedFqn(receiver) != SERVER_PLAYER &&
                        !Neo2612ServerPlayerShoulders.ownsCall(call, types)
                    ) {
                        replaceWithHelper(call, call.nameAsString, listOf(receiver))
                    }
                }
                "setEntityOnShoulder" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(PLAYER)) &&
                        !isSubtype(declaring, setOf(SERVER_PLAYER)) &&
                        resolvedErasedFqn(receiver) != SERVER_PLAYER
                    ) {
                        replaceWithHelper(call, "setEntityOnShoulder", listOf(receiver, call.getArgument(0)))
                    }
                }
                "sweepAttack" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(PLAYER))
                    ) {
                        replaceWithHelper(call, "sweepAttack", listOf(receiver))
                    }
                }
                "respawn" -> {
                    if (call.arguments.isEmpty() && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(PLAYER)) &&
                        !isSubtype(declaring, setOf(LOCAL_PLAYER)) &&
                        resolvedErasedFqn(receiver) != LOCAL_PLAYER
                    ) {
                        replaceWithHelper(call, "respawn", listOf(receiver))
                    }
                }

                // 5. MobEffect / MobEffectInstance / Shearable / TimeCheck
                "applyEffectTick" -> {
                    if (call.arguments.size == 2 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(MOB_EFFECT))
                    ) {
                        replaceWithHelper(call, "applyEffectTick", listOf(receiver, call.getArgument(0), call.getArgument(1)))
                    }
                }
                "tick" -> {
                    if (call.arguments.size == 2 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(MOB_EFFECT_INSTANCE))
                    ) {
                        replaceWithHelper(call, "tickMobEffectInstance", listOf(receiver, call.getArgument(0), call.getArgument(1)))
                    }
                }
                "shear" -> {
                    if (call.arguments.size == 1 && receiver != null &&
                        receiver !is SuperExpr && receiver !is ThisExpr &&
                        isSubtype(declaring, setOf(SHEARABLE))
                    ) {
                        replaceWithHelper(call, "shear", listOf(receiver, call.getArgument(0)))
                    }
                }
                "time" -> {
                    if (call.arguments.size == 1 && resolved.isStatic && owner == TIME_CHECK) {
                        replaceWithHelper(call, "timeCheck", listOf(call.getArgument(0)))
                    }
                }
                "shouldDespawnInPeaceful" -> {
                    if (call.arguments.isEmpty() && owner.startsWith("net.minecraft.") && isSubtype(declaring, setOf(MOB))) {
                        actions += call to {
                            val targetExpr = if (receiver == null || receiver is SuperExpr) ThisExpr() else receiver.clone()
                            val replacement = StaticJavaParser.parseExpression<Expression>("(!$targetExpr.getType().isAllowedInPeaceful())")
                            check(call.replace(replacement)) { "Failed to replace shouldDespawnInPeaceful call: $call" }
                        }
                    }
                }
                "copy" -> {
                    val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val selfMixinCopy = enclosing in itemEntityMixins && (receiver == null || receiver is ThisExpr)
                    if (!selfMixinCopy && call.arguments.isEmpty() && !resolved.isStatic &&
                        owner == ITEM_ENTITY && isSubtype(declaring, setOf(ITEM_ENTITY))
                    ) {
                        val recvExpr = if (receiver == null || receiver is SuperExpr) ThisExpr() else receiver
                        replaceWithHelper(call, "copyItemEntity", listOf(recvExpr))
                    }
                }
            }
        }

        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Server/entity adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.server.LegacyServerAndEntityAdapters"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val template = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyServerAndEntityAdapters.java.template")
        ).bufferedReader().use { it.readText() }
        val source = template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val MINECRAFT_SERVER = "net.minecraft.server.MinecraftServer"
        private const val LEVEL_DATA = "net.minecraft.world.level.storage.LevelData"
        private const val WRITABLE_LEVEL_DATA = "net.minecraft.world.level.storage.WritableLevelData"
        private const val SERVER_LEVEL_DATA = "net.minecraft.world.level.storage.ServerLevelData"
        private const val PRIMARY_LEVEL_DATA = "net.minecraft.world.level.storage.PrimaryLevelData"
        private const val DERIVED_LEVEL_DATA = "net.minecraft.world.level.storage.DerivedLevelData"
        private val LEVEL_DATA_TYPES = setOf(
            LEVEL_DATA,
            WRITABLE_LEVEL_DATA,
            SERVER_LEVEL_DATA,
            PRIMARY_LEVEL_DATA,
            DERIVED_LEVEL_DATA
        )
        private const val EXPLOSION = "net.minecraft.world.level.Explosion"
        private const val NATIVE_TYPE_REGISTRATION = "com.blamejared.crafttweaker_annotations.annotations.NativeTypeRegistration"
        private const val NATIVE_CONSTRUCTOR = "com.blamejared.crafttweaker_annotations.annotations.NativeConstructor"
        private val EXPLOSION_CTOR_PARAMS = listOf(
            "net.minecraft.world.level.Level",
            "net.minecraft.world.entity.Entity",
            "double",
            "double",
            "double",
            "float",
            "boolean",
            "net.minecraft.world.level.Explosion.BlockInteraction"
        )
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val ITEM_ENTITY = "net.minecraft.world.entity.item.ItemEntity"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val MOB = "net.minecraft.world.entity.Mob"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val LOCAL_PLAYER = "net.minecraft.client.player.LocalPlayer"
        private const val ARMOR_STAND = "net.minecraft.world.entity.decoration.ArmorStand"
        private const val BASE_COMMAND_BLOCK = "net.minecraft.world.level.BaseCommandBlock"
        private const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val MOB_EFFECT = "net.minecraft.world.effect.MobEffect"
        private const val MOB_EFFECT_INSTANCE = "net.minecraft.world.effect.MobEffectInstance"
        private const val SHEARABLE = "net.minecraft.world.entity.Shearable"
        private const val TIME_CHECK = "net.minecraft.world.level.storage.loot.predicates.TimeCheck"
        private val DAMAGE_OVERRIDE_METHODS = setOf("hurt", "actuallyHurt", "isInvulnerableTo")

        val names = listOf(
            "MinecraftServer",
            "LevelData",
            "ServerLevelData",
            "WritableLevelData",
            "Explosion",
            "createCommandSourceStack",
            "isInvulnerableTo",
            "getAllSlots",
            "canTakeItem",
            "canFireProjectileWeapon",
            "equipItemIfPossible",
            "wantsToPickUp",
            "getShoulderEntityLeft",
            "getShoulderEntityRight",
            "setEntityOnShoulder",
            "sweepAttack",
            "respawn",
            "applyEffectTick",
            "MobEffectInstance",
            "Shearable",
            "TimeCheck",
            "shouldDespawnInPeaceful",
            "ItemEntity"
        )
    }
}
