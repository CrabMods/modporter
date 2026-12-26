package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Preserve world actions and their command, harvest, loot, and portal contexts structurally. */
internal object Neo2612LegacyWorldActions {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        actions += trackGates(unit)
        actions += clearContainer(unit)
        actions += dynamicComponent(unit)
        actions += playerLootPredicate(unit)
        actions += lootDamageSource(unit)
        return actions
    }

    private fun trackGates(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "isLevelEnabled" && it.arguments.size == 1 }) {
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val levelParam = method.parameters.firstOrNull {
                runCatching { it.type.resolve().describe() == "net.minecraft.server.level.ServerLevel" }.getOrDefault(false)
            } ?: continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != "net.minecraft.server.MinecraftServer") continue
            val levelName = levelParam.nameAsString
            actions += { call.setScope(NameExpr(levelName)).setName("isAllowedToEnterPortal"); Unit }
        }
        return actions
    }


    private fun dynamicComponent(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return actions
        val resolve = owner.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "updateForEntity" && it.scope.orElse(null)?.toString() == "ComponentUtils" &&
                it.arguments.size == 4 && it.getArgument(2).isNullLiteralExpr && it.getArgument(3).toString() == "0"
        } ?: return actions
        val source = owner.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "CommandSourceStack" && it.arguments.size == 9 &&
                it.getArgument(4).toString() == "2" && it.getArgument(8).isNullLiteralExpr
        } ?: return actions
        actions += {
            val command = resolve.getArgument(0)
            val text = resolve.getArgument(1)
            resolve.arguments.clear()
            resolve.setName("resolve")
            val context = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.network.chat.ResolutionContext"), "create")
            context.addArgument(command)
            resolve.addArgument(context).addArgument(text)
            source.setArgument(4, StaticJavaParser.parseExpression("net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER"))
        }
        return actions
    }

    private fun playerLootPredicate(unit: CompilationUnit): List<() -> Unit> =
        unit.findAll(MethodCallExpr::class.java).filter { call ->
            if (call.nameAsString != "of" || call.arguments.size != 1) return@filter false
            val scopeStr = call.scope.orElse(null)?.toString() ?: return@filter false
            if (scopeStr !in setOf(
                    "EntityTypePredicate",
                    "net.minecraft.advancements.critereon.EntityTypePredicate",
                    "net.minecraft.advancements.criterion.EntityTypePredicate"
                )
            ) return@filter false
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            owner == null || owner in setOf(
                "net.minecraft.advancements.critereon.EntityTypePredicate",
                "net.minecraft.advancements.criterion.EntityTypePredicate"
            )
        }.map { predicate ->
            { if (predicate.arguments.size == 1) predicate.arguments.addFirst(StaticJavaParser.parseExpression("net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE")) }
        }

    private fun lootDamageSource(unit: CompilationUnit): List<() -> Unit> =
        unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getParamOrNull" && it.scope.orElse(null)?.toString() == "context" &&
                it.arguments.map(Any::toString) == listOf("LootContextParams.DAMAGE_SOURCE")
        }.map { read -> { read.setName("getOptionalParameter"); Unit } }

    private fun clearContainer(unit: CompilationUnit): List<() -> Unit> =
        unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            if (call.nameAsString != "tryClear" || call.scope.orElse(null)?.toString() != "Clearable" ||
                call.arguments.size != 1) return@mapNotNull null
            if (runCatching { call.resolve().declaringType().qualifiedName != "net.minecraft.world.Clearable" }.getOrDefault(true)) {
                return@mapNotNull null
            }
            val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return@mapNotNull null
            val target = call.getArgument(0).toString()
            val action: () -> Unit = {
                check(statement.replace(StaticJavaParser.parseStatement(
                    "if ($target instanceof Clearable) ((Clearable) $target).clearContent();")))
            }
            action
        }
}
