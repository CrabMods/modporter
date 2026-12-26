package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.util.Collections
import java.util.IdentityHashMap

/** Preserve the source handler body while adapting the target render and input entry points. */
internal object Neo2612ScreenContracts {
    /** The extraction name of a source render entry point, or null when the method keeps its name. */
    private fun extractionName(resolved: ResolvedMethodDeclaration): String? {
        if (resolved.name !in setOf("render", "renderBackground")) return null
        val ancestors = resolved.declaringType().allAncestors.map { it.qualifiedName } + resolved.declaringType().qualifiedName
        val isScreen = "net.minecraft.client.gui.screens.Screen" in ancestors
        val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
        if ((isScreen || "net.minecraft.client.gui.components.Renderable" in ancestors) &&
            parameters == listOf("net.minecraft.client.gui.GuiGraphics", "int", "int", "float") && resolved.returnType.isVoid) {
            return if (resolved.name == "render") "extractRenderState" else "extractBackground"
        }
        return null
    }

    fun plan(unit: CompilationUnit, inputHandlers: Set<MethodDeclaration> = emptySet()): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val removedCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in setOf("render", "renderBackground", "keyPressed", "checkHotbarKeyPressed")) continue
            if (method in inputHandlers) continue
            val resolved = method.resolve()
            val ancestors = resolved.declaringType().allAncestors.map { it.qualifiedName }
            val isScreen = "net.minecraft.client.gui.screens.Screen" in ancestors
            val isContainerScreen = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen" in ancestors
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            val mappedName = extractionName(resolved)
            mappedName?.let { target -> actions += { method.setName(target) } }
            if (method.nameAsString == "render" && mappedName == "extractRenderState" &&
                isScreen && !isContainerScreen && method.body.isPresent) {
                // 26.1.2 Screen#extractRenderStateWithTooltipAndSubtitles calls extractBackground before extractRenderState;
                // calling it again triggers GuiRenderState#blurBeforeThisStratum's "Can only blur once per frame" crash.
                val paramNames = method.parameters.map { it.nameAsString }
                val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val declaresOwnRenderBackground = owner?.methods?.any { m ->
                    m.nameAsString == "renderBackground" &&
                        m.parameters.size == 4 &&
                        runCatching { extractionName(m.resolve()) == "extractBackground" }.getOrDefault(false)
                } == true
                for (stmt in method.body.orElseThrow().statements) {
                    val exprStmt = stmt as? ExpressionStmt ?: continue
                    val call = exprStmt.expression as? MethodCallExpr ?: continue
                    if (call.nameAsString != "renderBackground" || call.arguments.size != 4) continue
                    if (!call.arguments.zip(paramNames).all { (arg, p) -> arg is NameExpr && arg.nameAsString == p }) continue
                    val scope = call.scope.orElse(null)
                    val allowedScope = when (scope) {
                        null -> true
                        is ThisExpr -> !scope.typeName.isPresent
                        is SuperExpr -> !scope.typeName.isPresent && !declaresOwnRenderBackground
                        else -> false
                    }
                    if (!allowedScope) continue
                    val resolvesToBackground = scope is SuperExpr ||
                        runCatching { extractionName(call.resolve()) == "extractBackground" }.getOrDefault(false)
                    if (!resolvesToBackground) continue
                    removedCalls.add(call)
                    actions += { exprStmt.remove() }
                }
            }
            if (isScreen && method.nameAsString == "keyPressed" && parameters == listOf("int", "int", "int") && resolved.returnType.describe() == "boolean") {
                require(method.body.isPresent)
                val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.parameters.map { it.nameAsString }
                var event = "modporterKeyEvent"
                var suffix = 0
                while (event in names) event = "modporterKeyEvent${++suffix}"
                val locals = method.parameters.map { it.nameAsString }.zip(listOf("key", "scancode", "modifiers"))
                val parameter = event
                actions += {
                    method.setParameters(NodeList(Parameter(StaticJavaParser.parseType("net.minecraft.client.input.KeyEvent"), parameter)))
                    locals.asReversed().forEach { (name, accessor) ->
                        method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement("int $name = $parameter.$accessor();"))
                    }
                }
            } else if (isContainerScreen && method.nameAsString == "checkHotbarKeyPressed" &&
                parameters == listOf("int", "int") && resolved.returnType.describe() == "boolean"
            ) {
                require(method.body.isPresent)
                val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.parameters.map { it.nameAsString }
                var event = "modporterKeyEvent"
                var suffix = 0
                while (event in names) event = "modporterKeyEvent${++suffix}"
                val locals = method.parameters.map { it.nameAsString }.zip(listOf("key", "scancode"))
                val parameter = event
                actions += {
                    method.setParameters(NodeList(Parameter(StaticJavaParser.parseType("net.minecraft.client.input.KeyEvent"), parameter)))
                    locals.asReversed().forEach { (name, accessor) ->
                        method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement("int $name = $parameter.$accessor();"))
                    }
                }
            }
        }
        // Calls bound to a renamed source declaration follow it; SDK/external Screen super.render/renderBackground also follow.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in removedCalls) continue
            if (call.nameAsString !in setOf("render", "renderBackground") || call.arguments.size != 4) continue
            val isSuper = call.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr
            val resolved = runCatching { call.resolve() }.getOrNull()
            if (resolved != null && resolved.toAst().orElse(null) is MethodDeclaration) {
                extractionName(resolved)?.let { target -> actions += { call.setName(target) } }
                continue
            }
            if (isSuper) {
                val enc = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val encAncestors = runCatching { enc.resolve().allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList())
                if ("net.minecraft.client.gui.screens.Screen" in encAncestors) {
                    val target = if (call.nameAsString == "render") "extractRenderState" else "extractBackground"
                    actions += { call.setName(target) }
                }
            }
        }
        return actions
    }
}
