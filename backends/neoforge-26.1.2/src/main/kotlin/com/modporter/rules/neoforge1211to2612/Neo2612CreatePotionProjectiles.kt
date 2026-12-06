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

/** Preserve Create's potion projectile, water identity and event-mediated impact contracts. */
internal class Neo2612CreatePotionProjectiles(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            MOUNTED_DISPENSER -> dispenser(unit)
            BURNER_HANDLER -> burner(unit)
            POTION_FLUID -> return listOf(potionFluid(unit))
            PIPE_EFFECT -> return listOf(instantEffect(unit, pipe = true))
            HIT_ACTIONS -> return listOf(chorusTeleport(unit), instantEffect(unit, pipe = false))
            else -> return emptyList()
        }
        val legacyImport = unit.imports.single { it.nameAsString == THROWN_POTION }
        return listOf(actions, { check(legacyImport.remove()) })
    }

    private fun dispenser(unit: CompilationUnit): () -> Unit {
        val creation = unit.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ThrownPotion" }
        val method = creation.findAncestor(MethodDeclaration::class.java).orElseThrow()
        val body = method.body.orElseThrow()
        require(creation.type.resolve().describe() == THROWN_POTION && creation.arguments.map(Any::toString) == listOf("level", "x", "y", "z") &&
            method.nameAsString == "getProjectile" && body.statements.size == 3 &&
            body.getStatement(0).asExpressionStmt().expression.asVariableDeclarationExpr().variables.single().nameAsString == "potion" &&
            body.getStatement(1).asExpressionStmt().expression.toString() == "potion.setItem(stack)" &&
            body.getStatement(2).asReturnStmt().expression.orElseThrow().toString() == "potion") {
            "Create's mounted potion dispenser no longer uses the source position and stack"
        }
        return {
            method.setBody(StaticJavaParser.parseBlock("""{
                return stack.is(net.minecraft.world.item.Items.LINGERING_POTION)
                    ? new $PROJECTILES.ThrownLingeringPotion(level, x, y, z, stack)
                    : new $PROJECTILES.ThrownSplashPotion(level, x, y, z, stack);
            }"""))
        }
    }

    private fun burner(unit: CompilationUnit): () -> Unit {
        val hook = unit.primaryType.orElseThrow().getMethodsByName("splashExtinguishesBurner").single()
        val test = hook.findAll(InstanceOfExpr::class.java).single { it.type.asString() == "ThrownPotion" }
        val pattern = test.pattern.orElseThrow().asTypePatternExpr()
        val guard = test.findAncestor(IfStmt::class.java).orElseThrow()
        val body = guard.parentNode.orElseThrow() as BlockStmt
        val water = hook.findAll(FieldAccessExpr::class.java).single { it.nameAsString == "WATER" }
        val compare = water.parentNode.orElseThrow() as BinaryExpr
        val waterField = water.resolve().asField()
        require(test.type.resolve().describe() == THROWN_POTION && test.expression.toString() == "projectile" && pattern.nameAsString == "entity" &&
            guard.condition.toString() == "!(projectile instanceof ThrownPotion entity)" && guard.thenStmt.isReturnStmt && guard.elseStmt.isEmpty &&
            compare.operator == BinaryExpr.Operator.EQUALS && compare.left.toString() == "potion" &&
            waterField.declaringType().qualifiedName == "net.minecraft.world.item.alchemy.Potions" &&
            waterField.type.describe() == "net.minecraft.core.Holder<net.minecraft.world.item.alchemy.Potion>") {
            "Create's burner water impact no longer checks the thrown potion and its registered water value"
        }
        return {
            val index = body.statements.indexOf(guard)
            val target = "$PROJECTILES.AbstractThrownPotion"
            check(guard.replace(StaticJavaParser.parseStatement("if (!(projectile instanceof $target)) return;")))
            body.addStatement(index + 1, StaticJavaParser.parseStatement("$target entity = ($target) projectile;"))
            check(water.replace(MethodCallExpr(water.clone(), "value")))
        }
    }

    private fun potionFluid(unit: CompilationUnit): () -> Unit {
        val owner = unit.primaryType.orElseThrow()
        val reads = listOf("getFluidFromPotionItem", "getFluidFromPotion").map { method ->
            val water = owner.getMethodsByName(method).single().findAll(FieldAccessExpr::class.java).single {
                it.nameAsString == "WATER" && it.scope.toString() == "Potions"
            }
            val comparison = water.parentNode.orElseThrow() as BinaryExpr
            val field = water.resolve().asField()
            require(comparison.operator == BinaryExpr.Operator.EQUALS && comparison.left.toString() == "potion" &&
                field.declaringType().qualifiedName == "net.minecraft.world.item.alchemy.Potions" &&
                field.type.describe() == "net.minecraft.core.Holder<net.minecraft.world.item.alchemy.Potion>")
            water
        }
        return { reads.forEach { water -> check(water.replace(MethodCallExpr(water.clone(), "value"))) } }
    }

    private fun chorusTeleport(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "onChorusFruitTeleport" }
        val variable = call.parentNode.orElseThrow() as VariableDeclarator
        val execute = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
        require(unit.imports.any { !it.isStatic && it.nameAsString == "net.neoforged.neoforge.event.EventHooks" } &&
            call.scope.orElseThrow().toString() == "EventHooks" &&
            call.arguments.map(Any::toString) == listOf("livingEntity", "teleportX", "teleportY", "teleportZ") &&
            variable.typeAsString == "EntityTeleportEvent.ChorusFruit" && variable.nameAsString == "event" &&
            execute.nameAsString == "execute" && execute.getParameter(0).nameAsString == "projectile")
        return {
            variable.setType("EntityTeleportEvent.ItemConsumption")
            call.setName("onItemConsumptionTeleport")
            call.arguments.add(1, NameExpr("projectile"))
        }
    }

    private fun instantEffect(unit: CompilationUnit, pipe: Boolean): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "applyInstantenousEffect" }
        val expected = if (pipe) listOf("null", "null", "entity", "effectInstance.getAmplifier()", "0.5D")
            else listOf("null", "null", "entity", "effect.getDuration()", "1.0")
        val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.effect.MobEffect" &&
            call.arguments.map(Any::toString) == expected && method.nameAsString == if (pipe) "apply" else "applyEffect")
        if (!pipe) {
            // The two source impact actions leave on the client before reaching this private helper.
            require(method.isPrivate && method.isStatic && unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == "applyEffect" } == 2)
            return {
                call.arguments.addFirst(StaticJavaParser.parseExpression("($SERVER_LEVEL) entity.level()"))
            }
        }
        val statement = call.parentNode.orElseThrow() as ExpressionStmt
        return {
            val target = call.clone()
            target.arguments.addFirst(StaticJavaParser.parseExpression("($SERVER_LEVEL) level"))
            val guarded = StaticJavaParser.parseStatement(
                "if (level instanceof $SERVER_LEVEL) { $target; }")
            check(statement.replace(guarded))
        }
    }

    private companion object {
        const val POTION_FLUID = "com.simibubi.create.content.fluids.potion.PotionFluidHandler"
        const val PIPE_EFFECT = "com.simibubi.create.impl.effect.PotionEffectHandler"
        const val HIT_ACTIONS = "com.simibubi.create.content.equipment.potatoCannon.AllPotatoProjectileEntityHitActions"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        const val MOUNTED_DISPENSER = "com.simibubi.create.AllMountedDispenseItemBehaviors"
        const val BURNER_HANDLER = "com.simibubi.create.content.processing.burner.BlazeBurnerHandler"
        const val THROWN_POTION = "net.minecraft.world.entity.projectile.ThrownPotion"
        const val PROJECTILES = "net.minecraft.world.entity.projectile.throwableitemprojectile"
    }
}
