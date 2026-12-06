package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Preserve Create world actions and their command, harvest and portal context. */
internal object Neo2612CreateWorldActions {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        return when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            "com.simibubi.create.content.trains.track.AllPortalTracks" -> trackGates(unit)
            "com.simibubi.create.infrastructure.command.CloneCommand" -> listOf(clearContainer(unit))
            "com.simibubi.create.content.logistics.factoryBoard.FactoryPanelBlock" -> listOf(panelHarvest(unit))
            "com.simibubi.create.foundation.utility.DynamicComponent" -> listOf(dynamicComponent(unit))
            "com.simibubi.create.foundation.compat.looting.ModporterLegacyLootingPolicy" -> listOf(playerLootPredicate(unit))
            "com.simibubi.create.foundation.mixin.LootingEnchantFunctionMixin" -> listOf(lootDamageSource(unit))
            else -> emptyList()
        }
    }

    private fun trackGates(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElseThrow()
        return listOf("nether" to "netherLevel", "fromProbe" to "portalInfo.newLevel()").map { (name, destination) ->
            val method = owner.getMethodsByName(name).single()
            val call = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isLevelEnabled" }
            val resolved = call.resolve()
            require(resolved.declaringType().qualifiedName == "net.minecraft.server.MinecraftServer" &&
                call.scope.orElseThrow().toString() == "minecraftServer" && call.arguments.map(Any::toString) == listOf(destination) &&
                method.getParameter(0).nameAsString == "level" &&
                method.getParameter(0).type.resolve().describe() == "net.minecraft.server.level.ServerLevel")
            val update: () -> Unit = { call.setScope(NameExpr("level")).setName("isAllowedToEnterPortal") }
            update
        }
    }

    private fun panelHarvest(unit: CompilationUnit): () -> Unit {
        val method = unit.primaryType.orElseThrow().getMethodsByName("onDestroyedByPlayer").single()
        val inherited = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "onDestroyedByPlayer" }
        val expected = listOf("state", "level", "pos", "player", "willHarvest", "fluid")
        require(method.parameters.map { it.nameAsString } == expected && inherited.scope.orElseThrow().isSuperExpr &&
            inherited.arguments.map(Any::toString) == expected && method.getParameter(3).typeAsString == "Player")
        return {
            method.parameters.add(4, StaticJavaParser.parseParameter("net.minecraft.world.item.ItemStack modporterTool"))
            inherited.arguments.add(4, NameExpr("modporterTool"))
        }
    }

    private fun dynamicComponent(unit: CompilationUnit): () -> Unit {
        val owner = unit.primaryType.orElseThrow()
        val resolve = owner.getMethodsByName("parseCustomText").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "updateForEntity" && it.scope.orElse(null)?.toString() == "ComponentUtils"
        }
        val source = owner.getMethodsByName("getCommandSource").single().findAll(ObjectCreationExpr::class.java).single {
            it.type.nameAsString == "CommandSourceStack"
        }
        require(resolve.arguments.size == 4 && resolve.getArgument(0).toString() == "getCommandSource(serverLevel, pos)" &&
            resolve.getArgument(2).isNullLiteralExpr && resolve.getArgument(3).toString() == "0" &&
            source.arguments.size == 9 && source.getArgument(4).toString() == "2" && source.getArgument(8).isNullLiteralExpr)
        return {
            val command = resolve.getArgument(0)
            val text = resolve.getArgument(1)
            resolve.arguments.clear()
            resolve.setName("resolve")
            val context = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.network.chat.ResolutionContext"), "create")
            context.addArgument(command)
            resolve.addArgument(context).addArgument(text)
            source.setArgument(4, StaticJavaParser.parseExpression("net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER"))
        }
    }

    private fun playerLootPredicate(unit: CompilationUnit): () -> Unit {
        val predicate = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "EntityTypePredicate" &&
                it.arguments.map(Any::toString) == listOf("EntityType.PLAYER")
        }
        return { predicate.arguments.addFirst(StaticJavaParser.parseExpression("net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE")) }
    }

    private fun lootDamageSource(unit: CompilationUnit): () -> Unit {
        val read = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getParamOrNull" && it.scope.orElse(null)?.toString() == "context" &&
                it.arguments.map(Any::toString) == listOf("LootContextParams.DAMAGE_SOURCE")
        }
        return { read.setName("getOptionalParameter") }
    }

    private fun clearContainer(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "tryClear" && it.scope.orElseThrow().toString() == "Clearable" &&
                it.arguments.map(Any::toString) == listOf("be")
        }
        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.Clearable")
        val statement = call.parentNode.orElseThrow() as ExpressionStmt
        return {
            check(statement.replace(StaticJavaParser.parseStatement(
                "if (be instanceof Clearable) ((Clearable) be).clearContent();")))
        }
    }
}
