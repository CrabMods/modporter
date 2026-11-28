package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver

/**
 * `VillagerData#getProfession()` returned the registered `VillagerProfession` value (1.21.1
 * `world/entity/npc/VillagerData.java:51`, its codec reads `BuiltInRegistries.VILLAGER_PROFESSION`). 26.1.2 made
 * `VillagerData` a record whose `profession()` is the registry `Holder` (26.1.2
 * `world/entity/npc/villager/VillagerData.java:14`), and every 1.21.1 profession constant became a `ResourceKey` with the
 * same field name and id (1.21.1 `VillagerProfession.java` `register("farmer", ...)`, 26.1.2 `VillagerProfession.java:40`
 * `createKey("farmer")`, all fifteen). Vanilla migrated its own comparison the same way (1.21.1 vs 26.1.2
 * `world/entity/ai/behavior/TradeWithVillager.java#tick` and `#figureOutWhatIAmWillingToTrade`):
 * - `data.getProfession() == VillagerProfession.X` (either operand order) is `data.profession().is(VillagerProfession.X)`
 *   and `!=` its negation. Identity of registered values is identity of their keys; an unregistered profession was
 *   identical to no constant, and a direct holder matches no key (26.1.2 `core/Holder.java:75`).
 * - Any other `getProfession()` is `profession().value()`, the same registered value.
 * The receiver is evaluated first in both forms; the constant is a static field read without evaluation effects.
 */
internal object Neo2612VillagerProfessions {
    private const val DATA = "net.minecraft.world.entity.npc.VillagerData"
    private const val PROFESSION = "net.minecraft.world.entity.npc.VillagerProfession"
    private val CONSTANTS = setOf("NONE", "ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER", "FISHERMAN", "FLETCHER",
        "LEATHERWORKER", "LIBRARIAN", "MASON", "NITWIT", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH")
    val names = listOf(DATA, PROFESSION)

    private fun constant(expression: Expression): Boolean {
        if (expression !is FieldAccessExpr && expression !is NameExpr) return false
        val resolved = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: return false
        if (!resolved.isField || !resolved.asField().isStatic || resolved.asField().declaringType().qualifiedName != PROFESSION) return false
        require(resolved.name in CONSTANTS) { "VillagerProfession.${resolved.name} has no proven 26.1.2 key: $expression" }
        return true
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getProfession" || call.arguments.isNotEmpty()) continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(DATA), types)) continue
                throw IllegalArgumentException("Cannot bind $call, whose 26.1.2 counterpart returns a profession holder: ${failure.message}")
            }
            if (resolved.declaringType().qualifiedName != DATA) continue
            val receiver = requireNotNull(call.scope.orElse(null)) { "VillagerData#getProfession without a receiver: $call" }
            val comparison = call.parentNode.orElse(null) as? BinaryExpr
            val other = comparison?.takeIf { it.operator == BinaryExpr.Operator.EQUALS || it.operator == BinaryExpr.Operator.NOT_EQUALS }
                ?.let { if (it.left === call) it.right else it.left }
            if (comparison != null && other != null && constant(other)) {
                actions += comparison to {
                    val placeholder = NullLiteralExpr()
                    receiver.replace(placeholder)
                    other.replace(NullLiteralExpr())
                    val holder = MethodCallExpr(receiver, "profession")
                    val test: Expression = MethodCallExpr(holder, "is", NodeList(other))
                    comparison.replace(if (comparison.operator == BinaryExpr.Operator.EQUALS) test
                        else UnaryExpr(test, UnaryExpr.Operator.LOGICAL_COMPLEMENT))
                }
                continue
            }
            actions += call to {
                val placeholder = NullLiteralExpr()
                receiver.replace(placeholder)
                call.replace(MethodCallExpr(MethodCallExpr(receiver, "profession"), "value"))
            }
        }
        return actions
    }
}
