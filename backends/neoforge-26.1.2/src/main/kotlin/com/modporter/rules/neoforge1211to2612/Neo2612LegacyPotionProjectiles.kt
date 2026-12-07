package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Preserve legacy potion projectile, water identity, and event-mediated impact contracts. */
internal class Neo2612LegacyPotionProjectiles {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        var removeThrownPotionImport = false

        // Mounted potion dispenser: new ThrownPotion(level, x, y, z) -> ThrownLingeringPotion / ThrownSplashPotion.
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "ThrownPotion" }) {
            if (runCatching { creation.type.resolve().describe() == THROWN_POTION }.getOrDefault(false) &&
                creation.arguments.map(Any::toString) == listOf("level", "x", "y", "z")) {
                val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val body = method.body.orElse(null) ?: continue
                val setExpr = (body.statements.getOrNull(1) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
                val retExpr = (body.statements.getOrNull(2) as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
                if (method.nameAsString == "getProjectile" && body.statements.size == 3 &&
                    setExpr?.toString() == "potion.setItem(stack)" &&
                    retExpr?.toString() == "potion") {
                    removeThrownPotionImport = true
                    actions += {
                        method.setBody(StaticJavaParser.parseBlock("""{
                            return stack.is(net.minecraft.world.item.Items.LINGERING_POTION)
                                ? new $PROJECTILES.ThrownLingeringPotion(level, x, y, z, stack)
                                : new $PROJECTILES.ThrownSplashPotion(level, x, y, z, stack);
                        }"""))
                    }
                }
            }
        }

        // Splash water extinguisher: !(projectile instanceof ThrownPotion entity) -> AbstractThrownPotion.
        for (test in unit.findAll(InstanceOfExpr::class.java).filter { it.type.asString() == "ThrownPotion" }) {
            if (runCatching { test.type.resolve().describe() != THROWN_POTION }.getOrDefault(true)) continue
            val pattern = test.pattern.orElse(null)?.let { if (it.isTypePatternExpr) it.asTypePatternExpr() else null } ?: continue
            val guard = test.findAncestor(IfStmt::class.java).orElse(null) ?: continue
            val body = guard.parentNode.orElse(null) as? BlockStmt ?: continue
            if (guard.thenStmt.isReturnStmt && guard.elseStmt.isEmpty) {
                removeThrownPotionImport = true
                val exprName = test.expression.toString()
                val varName = pattern.nameAsString
                actions += {
                    val index = body.statements.indexOf(guard)
                    val target = "$PROJECTILES.AbstractThrownPotion"
                    check(guard.replace(StaticJavaParser.parseStatement("if (!($exprName instanceof $target)) return;")))
                    body.addStatement(index + 1, StaticJavaParser.parseStatement("$target $varName = ($target) $exprName;"))
                }
            }
        }

        if (removeThrownPotionImport) {
            unit.imports.filter { it.nameAsString == THROWN_POTION }.forEach { imported ->
                actions += {
                    if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == "ThrownPotion" }) {
                        imported.remove()
                    }
                }
            }
        }

        // Potions.WATER (Holder<Potion>) compared to a Potion instance -> Potions.WATER.value().
        for (water in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "WATER" && it.scope.toString() == "Potions" }) {
            val compare = water.parentNode.orElse(null) as? BinaryExpr ?: continue
            if (compare.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)) continue
            val field = runCatching { water.resolve().asField() }.getOrNull() ?: continue
            if (field.declaringType().qualifiedName != "net.minecraft.world.item.alchemy.Potions" ||
                field.type.describe() != "net.minecraft.core.Holder<net.minecraft.world.item.alchemy.Potion>") continue
            val other = if (compare.left === water) compare.right else compare.left
            val otherType = runCatching { other.calculateResolvedType().describe() }.getOrNull()
            if (otherType == "net.minecraft.world.item.alchemy.Potion") {
                actions += { check(water.replace(MethodCallExpr(water.clone(), "value"))); Unit }
            }
        }

        // EventHooks.onChorusFruitTeleport -> onItemConsumptionTeleport(..., projectile, ...).
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "onChorusFruitTeleport" }) {
            val variable = call.parentNode.orElse(null) as? VariableDeclarator ?: continue
            val execute = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (call.scope.orElse(null)?.toString() == "EventHooks" &&
                variable.typeAsString == "EntityTeleportEvent.ChorusFruit" &&
                execute.parameters.isNotEmpty()) {
                val projectileParam = execute.getParameter(0).nameAsString
                actions += {
                    variable.setType("EntityTeleportEvent.ItemConsumption")
                    call.setName("onItemConsumptionTeleport")
                    call.arguments.add(1, NameExpr(projectileParam))
                }
            }
        }

        return actions
    }

    private companion object {
        const val THROWN_POTION = "net.minecraft.world.entity.projectile.ThrownPotion"
        const val PROJECTILES = "net.minecraft.world.entity.projectile.throwableitemprojectile"
    }
}
