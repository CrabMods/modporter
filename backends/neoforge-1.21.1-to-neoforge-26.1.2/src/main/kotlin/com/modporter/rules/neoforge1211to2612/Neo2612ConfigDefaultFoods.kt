// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Find config-time default food lists made from the native item's default stack. In 26.1.2 the stack can't be
 * constructed during config loading. Leave selection by explicit config in place and publish the default list
 * when DefaultDataComponentsBoundEvent reports the registry is ready (NeoForge 26.1.2.126, event source SHA-256
 * 9cbbaa4284c1e21666a8a441d5e38ba2a2b6b05cd6377d1e81fd1175f1395b48).
 */
internal class Neo2612ConfigDefaultFoods(private val project: Path, private val pkg: String, private val types: TypeSolver?) {
    private val helper = "$pkg.AfterItemComponents"
    private var used = false

    private fun subscriber(method: MethodDeclaration): Boolean {
        val event = method.parameters.singleOrNull() ?: return false
        return method.isStatic && method.isAnnotationPresent("SubscribeEvent") &&
            runCatching { event.type.resolve().describe() }.getOrNull() in CONFIG_EVENTS
    }

    private fun onConfigPath(unit: CompilationUnit, method: MethodDeclaration): Boolean {
        if (subscriber(method)) return true
        if (!method.isPrivate || !method.isStatic || method.parameters.isNotEmpty()) return false
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }) return false
        val callers = unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == method.nameAsString && call.arguments.isEmpty() &&
                runCatching { call.resolve().qualifiedSignature }.getOrNull() == signature
        }
        return callers.isNotEmpty() && callers.all { caller ->
            caller.findAncestor(MethodDeclaration::class.java).map(::subscriber).orElse(false)
        }
    }

    private fun nativeFoodQuery(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "getFoodProperties" || call.arguments.size != 1 || !call.getArgument(0).isNullLiteralExpr) return false
        val stack = call.scope.orElse(null) as? MethodCallExpr ?: return false
        if (stack.nameAsString != "getDefaultInstance" || stack.arguments.isNotEmpty()) return false
        val owner = runCatching { (types?.let { Neo2612Resolution.method(stack, it) } ?: stack.resolve()).declaringType().qualifiedName }.getOrNull()
        return owner == ITEM
    }

    private fun sourceItemList(assignment: AssignExpr): Boolean {
        val terminal = assignment.value as? MethodCallExpr ?: return false
        if (terminal.nameAsString != "toList" || terminal.arguments.isNotEmpty()) return false
        val chain = generateSequence(terminal) { it.scope.orElse(null) as? MethodCallExpr }.toList()
        val stream = chain.last()
        if (stream.nameAsString != "stream" || stream.arguments.isNotEmpty() || chain.size < 3 ||
            chain.drop(1).dropLast(1).any { it.nameAsString != "filter" || it.arguments.size != 1 || !it.getArgument(0).isLambdaExpr }) return false
        val registry = stream.scope.orElse(null)
        val resolved = runCatching {
            when (registry) {
                is FieldAccessExpr -> registry.resolve()
                is NameExpr -> registry.resolve()
                else -> null
            }
        }.getOrNull()
        return resolved?.isField == true && resolved.name == "ITEM" && resolved.asField().declaringType().qualifiedName == BUILTIN
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (current in unit.findAll(AssignExpr::class.java)) {
            val wrapper = current.findAncestor(LambdaExpr::class.java).orElse(null)?.parentNode?.orElse(null) as? MethodCallExpr
            if (wrapper?.nameAsString == "defer" && wrapper.scope.map { it.toString() }.orElse(null) == helper) continue
            if (current.operator != AssignExpr.Operator.ASSIGN || !sourceItemList(current)) continue
            val calls = current.value.findAll(MethodCallExpr::class.java)
            if (calls.none(::nativeFoodQuery)) continue
            val method = current.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (!onConfigPath(unit, method)) continue
            val target = current.target as? NameExpr ?: throw IllegalArgumentException("Config food list needs a direct source-owned field: $current")
            val resolved = target.resolve().asField()
            require(resolved.isStatic && resolved.type.describe() == "java.util.List<$ITEM>" && calls.all { it.nameAsString in PURE_LIST_CALLS }) {
                "Cannot move a config food list with unproven field type or effects: $current"
            }
            val key = "${resolved.declaringType().qualifiedName}#${target.nameAsString}"
            val choice = current.findAncestor(IfStmt::class.java).orElse(null)
            val defaultBlock = choice?.elseStmt?.orElse(null) as? BlockStmt
            val defaultStatement = defaultBlock?.statements?.singleOrNull() as? ExpressionStmt
            val explicitBlock = choice?.thenStmt as? BlockStmt
            val explicitStatement = explicitBlock?.statements?.singleOrNull() as? ExpressionStmt
            val explicit = explicitStatement?.expression as? AssignExpr
            require(defaultStatement != null && defaultStatement.expression === current && explicit != null &&
                explicit.operator == AssignExpr.Operator.ASSIGN && (explicit.target as? NameExpr)?.nameAsString == target.nameAsString) {
                "Config food list has no closed explicit/default choice: $current; enclosing choice: $choice"
            }
            val otherWrites = unit.findAll(AssignExpr::class.java).filter { assignment ->
                assignment.target.toString() == target.nameAsString && assignment !== current && assignment !== explicit
            }
            val localReads = method.findAll(NameExpr::class.java).filter { it.nameAsString == target.nameAsString }
            require(otherWrites.isEmpty() && localReads.all { it === current.target || it === explicit.target }) {
                "Config food list is read or written elsewhere before its default components are bound: $target"
            }
            used = true
            actions += {
                // Render the current AST after the food-value family has migrated the two original queries.
                val defaultCall = StaticJavaParser.parseStatement("$helper.defer(\"$key\", () -> { $current; });")
                val explicitCall = StaticJavaParser.parseStatement("$helper.replace(\"$key\", () -> { $explicit; });")
                check(defaultStatement.replace(defaultCall))
                check(requireNotNull(explicitStatement).replace(explicitCall))
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val mod = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "Config food deferral needs an owning mod" }
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/AfterItemComponents.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", mod)
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(ReportNote("Config default foods",
        "Create the default food list after the target binds item components. An explicit config list still applies immediately and supersedes a pending default."))

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val BUILTIN = "net.minecraft.core.registries.BuiltInRegistries"
        val CONFIG_EVENTS = setOf("net.neoforged.fml.event.config.ModConfigEvent.Loading", "net.neoforged.fml.event.config.ModConfigEvent.Reloading")
        val PURE_LIST_CALLS = setOf("stream", "filter", "toList", "getDefaultInstance", "getFoodProperties", "nutrition", "contains")
    }
}
