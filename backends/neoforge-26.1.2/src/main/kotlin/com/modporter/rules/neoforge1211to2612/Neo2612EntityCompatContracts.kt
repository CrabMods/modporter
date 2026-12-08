package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Migrates 1.21.1 entity/mob/neutral-mob/inventory-carrier compat contracts:
 * - `Mob#isSunBurnTick()` calls via a hash-bound `@Invoker` mixin on `Mob`
 * - `LivingEntity#canAttackType(EntityType<?>)` overrides & callers via `LegacyCanAttackType` + `canAttack(LivingEntity)`
 * - `Mob#wantsToPickUp(ItemStack)` overrides & 1-arg callers via 2-arg `(ServerLevel, ItemStack)` bridge
 * - `InventoryCarrier#pickUpItem(Mob, InventoryCarrier, ItemEntity)` 3-arg calls
 * - `EntityGetter`/`Level#getNearbyEntities(Class, TargetingConditions, LivingEntity, AABB)` 4-arg calls
 * - External `NeutralMob#setPersistentAngerTarget(UUID)` & `setRemainingPersistentAngerTime(int)` calls
 */
internal class Neo2612EntityCompatContracts(
    private val project: Path,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy {
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity"
    }
    private val compatFqn by lazy { "$pkg.LegacyEntityCompat" }
    private val canAttackIfaceFqn by lazy { "$pkg.LegacyCanAttackType" }
    private val sunBurnMethod by lazy { "modporter\$${Neo2612Datagen().modId(project)}\$isSunBurnTick" }

    private var compatUsed = false
    private var canAttackIfaceUsed = false
    private var sunBurnInvokerFqn: String? = null
    private val lateActionsMap = java.util.IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    private fun isSubtype(decl: ResolvedReferenceTypeDeclaration?, targetFqn: String): Boolean =
        decl != null && (decl.qualifiedName == targetFqn ||
            runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false))

    private fun ensureSunBurnInvoker(): String {
        sunBurnInvokerFqn?.let { return it }
        val registered = mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyMobSunBurnInvoker",
                target = MOB,
                targetSource = "net/minecraft/world/entity/Mob.java",
                targetSourceSha256 = "e212c6b65898750bcfbd7dd357b762343fa93b87c01329b8e9ce7296ae22ce56",
                family = "legacy Mob#isSunBurnTick invoker",
                source = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.minecraft.world.entity.Mob;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Invoker;

                    @Mixin(Mob.class)
                    public interface LegacyMobSunBurnInvoker {
                        @Invoker("isSunBurnTick")
                        boolean $sunBurnMethod();
                    }
                """.trimIndent() + "\n"
            )
        )
        sunBurnInvokerFqn = registered
        return registered
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val unitLate = lateActionsMap.getOrPut(unit) { mutableListOf() }

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val resolvedCls = runCatching { cls.resolve() }.getOrNull() ?: continue

            // 1. LivingEntity#canAttackType(EntityType<?>) overrides
            if (isSubtype(resolvedCls, LIVING_ENTITY)) {
                for (m in cls.methods) {
                    if (m.isStatic || m.nameAsString != "canAttackType" || m.parameters.size != 1) continue
                    val pType = runCatching { m.getParameter(0).type.resolve().erasure().describe() }.getOrNull() ?: continue
                    if (pType != ENTITY_TYPE || m.type.asString() != "boolean") continue
                    compatUsed = true
                    canAttackIfaceUsed = true
                    val superCalls = m.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "canAttackType" && it.arguments.size == 1 && it.scope.orElse(null) is SuperExpr
                    }
                    actions += {
                        m.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        for (sc in superCalls) {
                            sc.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(compatFqn),
                                    "superCanAttackType",
                                    NodeList(ThisExpr(), sc.getArgument(0).clone())
                                )
                            )
                        }
                    }
                    val hasCanAttack = cls.methods.any { other ->
                        other.nameAsString == "canAttack" && other.parameters.size == 1 &&
                            runCatching { other.getParameter(0).type.resolve().describe() }.getOrNull() == LIVING_ENTITY
                    }
                    unitLate += {
                        if (cls.implementedTypes.none { it.asString().endsWith("LegacyCanAttackType") }) {
                            cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(canAttackIfaceFqn))
                        }
                        if (!hasCanAttack && cls.methods.none { other ->
                                other.nameAsString == "canAttack" && other.parameters.size == 1
                            }
                        ) {
                            cls.addMember(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@Override public boolean canAttack($LIVING_ENTITY modporterTarget) { return this.canAttackType(modporterTarget.getType()) && super.canAttack(modporterTarget); }"
                                )
                            )
                        }
                    }
                }
            }

            // 2. Mob#wantsToPickUp(ItemStack) overrides -> 2-arg (ServerLevel, ItemStack) bridge
            if (isSubtype(resolvedCls, MOB)) {
                for (m in cls.methods) {
                    if (m.isStatic || m.nameAsString != "wantsToPickUp" || m.parameters.size != 1) continue
                    val pType = runCatching { m.getParameter(0).type.resolve().describe() }.getOrNull() ?: continue
                    if (pType != ITEM_STACK || m.type.asString() != "boolean") continue
                    val superCalls = m.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "wantsToPickUp" && it.arguments.size == 1 && it.scope.orElse(null) is SuperExpr
                    }
                    val hasTargetOverride = cls.methods.any { other ->
                        other.nameAsString == "wantsToPickUp" && other.parameters.size == 2
                    }
                    actions += {
                        m.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        for (sc in superCalls) {
                            val arg = sc.getArgument(0).clone()
                            sc.replace(
                                StaticJavaParser.parseExpression(
                                    "(this.level() instanceof net.minecraft.server.level.ServerLevel modporterPickUpLevel && super.wantsToPickUp(modporterPickUpLevel, $arg))"
                                )
                            )
                        }
                    }
                    if (!hasTargetOverride) {
                        unitLate += {
                            if (cls.methods.none { other -> other.nameAsString == "wantsToPickUp" && other.parameters.size == 2 }) {
                                cls.addMember(
                                    StaticJavaParser.parseBodyDeclaration(
                                        "@Override public boolean wantsToPickUp(net.minecraft.server.level.ServerLevel modporterLevel, $ITEM_STACK modporterStack) { return this.wantsToPickUp(modporterStack); }"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val argc = call.arguments.size
            when (name) {
                "isSunBurnTick" -> if (argc == 0 && call.scope.orElse(null) !is SuperExpr) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != MOB) continue
                    val invoker = ensureSunBurnInvoker()
                    val receiver = call.scope.orElseGet { ThisExpr() }
                    actions += {
                        call.replace(
                            StaticJavaParser.parseExpression("(($invoker) (Object) ($receiver)).$sunBurnMethod()")
                        )
                    }
                }
                "canAttackType" -> if (argc == 1 && call.scope.orElse(null) !is SuperExpr) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName !in PLATFORM_CAN_ATTACK_OWNERS) continue
                    compatUsed = true
                    val receiver = call.scope.orElseGet { ThisExpr() }
                    actions += {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compatFqn),
                                "canAttackType",
                                NodeList(receiver.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "wantsToPickUp" -> if (argc == 1 && call.scope.orElse(null) !is SuperExpr) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != MOB) continue
                    compatUsed = true
                    val receiver = call.scope.orElseGet { ThisExpr() }
                    actions += {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compatFqn),
                                "wantsToPickUp",
                                NodeList(receiver.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "pickUpItem" -> if (argc == 3) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != INVENTORY_CARRIER) continue
                    compatUsed = true
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(compatFqn))
                    }
                }
                "getNearbyEntities" -> if (argc == 4 && call.scope.isPresent) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName !in setOf(ENTITY_GETTER, LEVEL)) continue
                    val scopeExpr = call.scope.get()
                    val scopeFqn = runCatching { Neo2612Resolution.type(scopeExpr, types).describe() }.getOrNull()
                    if (scopeFqn == SERVER_LEVEL) continue
                    compatUsed = true
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(compatFqn))
                        call.arguments.addFirst(scopeExpr.clone())
                    }
                }
                "setPersistentAngerTarget" -> if (argc == 1) {
                    val arg0 = call.getArgument(0)
                    if (arg0 is NullLiteralExpr) continue
                    val argFqn = runCatching { Neo2612Resolution.type(arg0, types).describe() }.getOrNull()
                    if (argFqn != "java.util.UUID") continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != NEUTRAL_MOB) continue
                    // Internal NeutralMob subclasses rename their own setPersistentAngerTarget(UUID) in ServerAndDatagenContracts;
                    // only wrap external calls that still target the 26.1.2 interface taking EntityReference<LivingEntity>.
                    val scope = call.scope.orElse(null)
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val selfRename = (scope == null || scope is ThisExpr) && encCls?.methods?.any { m ->
                        m.nameAsString == "setPersistentAngerTarget" && m.parameters.size == 1 &&
                            m.getParameter(0).type.asString().substringAfterLast('.') == "UUID"
                    } == true
                    if (selfRename) continue
                    compatUsed = true
                    actions += {
                        call.setArgument(
                            0,
                            MethodCallExpr(StaticJavaParser.parseExpression(compatFqn), "angerTarget", NodeList(arg0.clone()))
                        )
                    }
                }
                "setRemainingPersistentAngerTime" -> if (argc == 1) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != NEUTRAL_MOB) continue
                    val scope = call.scope.orElse(null)
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val selfDeclared = (scope == null || scope is ThisExpr) && encCls?.methods?.any { m ->
                        m.nameAsString == "setRemainingPersistentAngerTime" && m.parameters.size == 1
                    } == true
                    if (selfDeclared) continue
                    compatUsed = true
                    val receiver = scope ?: ThisExpr()
                    actions += {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compatFqn),
                                "setRemainingPersistentAngerTime",
                                NodeList(receiver.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
            }
        }
        return actions
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = lateActionsMap[unit].orEmpty()

    fun generated(): Map<Path, String> {
        if (!compatUsed && !canAttackIfaceUsed) return emptyMap()
        val result = linkedMapOf<Path, String>()
        val root = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        if (canAttackIfaceUsed) {
            result[root.resolve("LegacyCanAttackType.java")] = readTemplate("LegacyCanAttackType")
        }
        if (compatUsed) {
            result[root.resolve("LegacyEntityCompat.java")] = readTemplate("LegacyEntityCompat")
        }
        return result
    }

    private fun readTemplate(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("\r\n", "\n")

    private companion object {
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val MOB = "net.minecraft.world.entity.Mob"
        const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val INVENTORY_CARRIER = "net.minecraft.world.entity.npc.InventoryCarrier"
        const val ENTITY_GETTER = "net.minecraft.world.level.EntityGetter"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        const val NEUTRAL_MOB = "net.minecraft.world.entity.NeutralMob"
        val PLATFORM_CAN_ATTACK_OWNERS = setOf(
            LIVING_ENTITY,
            MOB,
            "net.minecraft.world.entity.animal.IronGolem",
            "net.minecraft.world.entity.animal.golem.IronGolem",
            "net.minecraft.world.entity.monster.Phantom"
        )
    }
}
