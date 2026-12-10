package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.resolution.TypeSolver
import java.util.Collections
import java.util.IdentityHashMap

/**
 * `VillagerData#getProfession()` returned the registered `VillagerProfession` value (1.21.1
 * `world/entity/npc/VillagerData.java:51`, its codec reads `BuiltInRegistries.VILLAGER_PROFESSION`). 26.1.2 made
 * `VillagerData` a record whose `profession()` and `type()` are registry `Holder`s (26.1.2
 * `world/entity/npc/villager/VillagerData.java:14`), and every 1.21.1 profession and villager-type constant became
 * a `ResourceKey`.
 */
internal object Neo2612VillagerProfessions {
    private const val DATA = "net.minecraft.world.entity.npc.VillagerData"
    private const val PROFESSION = "net.minecraft.world.entity.npc.VillagerProfession"
    private const val PROFESSION_NEW = "net.minecraft.world.entity.npc.villager.VillagerProfession"
    private const val VILLAGER_TYPE = "net.minecraft.world.entity.npc.VillagerType"
    private const val RECIPE_TYPE = "net.minecraft.world.item.crafting.RecipeType"
    private const val REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
    private val CONSTANTS = setOf("NONE", "ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER", "FISHERMAN", "FLETCHER",
        "LEATHERWORKER", "LIBRARIAN", "MASON", "NITWIT", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH")
    private val TYPE_CONSTANTS = setOf("DESERT", "JUNGLE", "PLAINS", "SAVANNA", "SNOW", "SWAMP", "TAIGA")
    val names = listOf(DATA, PROFESSION, PROFESSION_NEW, VILLAGER_TYPE, "net.minecraft.world.entity.npc.villager.VillagerType")

    private fun constant(expression: Expression): Boolean = constantOf(expression, PROFESSION, CONSTANTS)

    private fun constantOf(expression: Expression, ownerFqn: String, allowed: Set<String>): Boolean {
        if (expression !is FieldAccessExpr && expression !is NameExpr) return false
        val resolved = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: return false
        if (!resolved.isField || !resolved.asField().isStatic) return false
        val declFqn = resolved.asField().declaringType().qualifiedName
        val matchesOwner = declFqn == ownerFqn || (ownerFqn == PROFESSION && declFqn == PROFESSION_NEW)
        if (!matchesOwner) return false
        if (ownerFqn == PROFESSION) {
            require(resolved.name in allowed) { "VillagerProfession.${resolved.name} has no proven 26.1.2 key: $expression" }
        } else if (resolved.name !in allowed) {
            return false
        }
        return true
    }

    private fun holderExpr(arg: Expression, registryField: String, isKeyConstant: Boolean): Expression {
        val lookupMethod = if (isKeyConstant) "getOrThrow" else "wrapAsHolder"
        return MethodCallExpr(
            FieldAccessExpr(StaticJavaParser.parseExpression(REGISTRIES), registryField),
            lookupMethod,
            NodeList(arg)
        )
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val claimedTypeConsts = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        val claimedProfConsts = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 3) continue
            val resolvedType = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (resolvedType != DATA) continue
            val arg0 = creation.getArgument(0)
            val arg1 = creation.getArgument(1)
            val typeIsConst = constantOf(arg0, VILLAGER_TYPE, TYPE_CONSTANTS)
            val profIsConst = constantOf(arg1, PROFESSION, CONSTANTS)
            if (typeIsConst) claimedTypeConsts += arg0
            if (profIsConst) claimedProfConsts += arg1
            actions += creation to {
                val t = creation.getArgument(0).clone()
                val p = creation.getArgument(1).clone()
                creation.setArgument(0, holderExpr(t, "VILLAGER_TYPE", typeIsConst))
                creation.setArgument(1, holderExpr(p, "VILLAGER_PROFESSION", profIsConst))
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val callName = call.nameAsString
            when (callName) {
                "getProfession", "getType" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val isProf = callName == "getProfession"
                    val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                        if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(DATA), types)) continue
                        if (!isProf && comparedWithRecipeType(call, types)) continue
                        throw IllegalArgumentException("Cannot bind $call, whose 26.1.2 counterpart returns a holder: ${failure.message}")
                    }
                    if (resolved.declaringType().qualifiedName != DATA) continue
                    val receiver = requireNotNull(call.scope.orElse(null)) { "VillagerData#$callName without a receiver: $call" }
                    val holderMethod = if (isProf) "profession" else "type"
                    val constOwner = if (isProf) PROFESSION else VILLAGER_TYPE
                    val constSet = if (isProf) CONSTANTS else TYPE_CONSTANTS
                    val comparison = referenceComparison(call)
                    val other = comparison
                        ?.let { if (it.left === call) it.right else it.left }
                    if (comparison != null && other != null && constantOf(other, constOwner, constSet)) {
                        if (isProf) claimedProfConsts += other else claimedTypeConsts += other
                        actions += comparison to {
                            val placeholder = NullLiteralExpr()
                            receiver.replace(placeholder)
                            other.replace(NullLiteralExpr())
                            val holder = MethodCallExpr(receiver, holderMethod)
                            val test: Expression = MethodCallExpr(holder, "is", NodeList(other))
                            comparison.replace(if (comparison.operator == BinaryExpr.Operator.EQUALS) test
                                else UnaryExpr(test, UnaryExpr.Operator.LOGICAL_COMPLEMENT))
                        }
                        continue
                    }
                    actions += call to {
                        val placeholder = NullLiteralExpr()
                        receiver.replace(placeholder)
                        call.replace(MethodCallExpr(MethodCallExpr(receiver, holderMethod), "value"))
                    }
                }
                "setType", "setProfession" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != DATA) continue
                    val isType = callName == "setType"
                    val arg0 = call.getArgument(0)
                    val isConst = constantOf(arg0, if (isType) VILLAGER_TYPE else PROFESSION, if (isType) TYPE_CONSTANTS else CONSTANTS)
                    if (isConst) {
                        if (isType) claimedTypeConsts += arg0 else claimedProfConsts += arg0
                    }
                    val targetMethod = if (isType) "withType" else "withProfession"
                    val registryField = if (isType) "VILLAGER_TYPE" else "VILLAGER_PROFESSION"
                    actions += call to {
                        val clonedArg = call.getArgument(0).clone()
                        call.setName(targetMethod)
                        call.setArgument(0, holderExpr(clonedArg, registryField, isConst))
                    }
                }
                "getLevel" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != DATA) continue
                    actions += call to { call.setName("level") }
                }
                "setLevel" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != DATA) continue
                    actions += call to { call.setName("withLevel") }
                }
            }
        }

        // Standalone 1.21.1 VillagerType.<CONST> and VillagerProfession.<CONST> became ResourceKey<?> in 26.1.2.
        for (expr in unit.findAll(FieldAccessExpr::class.java)) {
            if (expr in claimedTypeConsts || expr in claimedProfConsts) continue
            if (expr.parentNode.orElse(null) is SwitchEntry) continue
            when {
                expr.nameAsString in TYPE_CONSTANTS && constantOf(expr, VILLAGER_TYPE, TYPE_CONSTANTS) -> {
                    actions += expr to {
                        expr.replace(
                            MethodCallExpr(
                                FieldAccessExpr(StaticJavaParser.parseExpression(REGISTRIES), "VILLAGER_TYPE"),
                                "getValueOrThrow",
                                NodeList(expr.clone())
                            )
                        )
                    }
                }
                expr.nameAsString in CONSTANTS && constantOf(expr, PROFESSION, CONSTANTS) -> {
                    actions += expr to {
                        expr.replace(
                            MethodCallExpr(
                                FieldAccessExpr(StaticJavaParser.parseExpression(REGISTRIES), "VILLAGER_PROFESSION"),
                                "getValueOrThrow",
                                NodeList(expr.clone())
                            )
                        )
                    }
                }
            }
        }
        return actions
    }

    private fun referenceComparison(call: MethodCallExpr): BinaryExpr? =
        (call.parentNode.orElse(null) as? BinaryExpr)?.takeIf {
            (it.left === call || it.right === call) &&
                (it.operator == BinaryExpr.Operator.EQUALS || it.operator == BinaryExpr.Operator.NOT_EQUALS)
        }

    /** On 1.21.1, the final VillagerType returned by VillagerData#getType does not implement RecipeType. */
    private fun comparedWithRecipeType(call: MethodCallExpr, types: TypeSolver): Boolean {
        val comparison = referenceComparison(call) ?: return false
        val peer = if (comparison.left === call) comparison.right else comparison.left
        val type = runCatching { Neo2612Resolution.type(peer, types) }.getOrNull() ?: return false
        return type.isReferenceType && type.asReferenceType().qualifiedName == RECIPE_TYPE
    }
}
