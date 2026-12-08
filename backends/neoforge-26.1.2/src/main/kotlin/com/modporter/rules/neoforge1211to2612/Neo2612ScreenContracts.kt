package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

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
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString == "renderBlurredBackground") {
                val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
                val ancestors = resolved.declaringType().allAncestors.map { it.qualifiedName }
                val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                if ("net.minecraft.client.gui.screens.Screen" in ancestors && parameters == listOf("float") && resolved.returnType.isVoid) {
                    val paramName = method.getParameter(0).nameAsString
                    val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + paramName
                    var gfxParam = "modporterGraphics"
                    var suffix = 0
                    while (gfxParam in names) gfxParam = "modporterGraphics${++suffix}"
                    val superCalls = method.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "renderBlurredBackground" && it.arguments.size == 1 && it.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr
                    }
                    val needsPartialTick = method.findAll(NameExpr::class.java).any { use ->
                        use.nameAsString == paramName && superCalls.none { sc -> sc.arguments.any { it === use } }
                    }
                    actions += {
                        method.setName("extractBlurredBackground")
                        method.setParameters(NodeList(Parameter(StaticJavaParser.parseType("net.minecraft.client.gui.GuiGraphicsExtractor"), gfxParam)))
                        for (sc in superCalls) {
                            sc.setName("extractBlurredBackground")
                            sc.setArguments(NodeList(NameExpr(gfxParam)))
                        }
                        if (needsPartialTick && method.body.isPresent) {
                            method.body.get().statements.addFirst(
                                StaticJavaParser.parseStatement(
                                    "float $paramName = net.minecraft.client.Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);"
                                )
                            )
                        }
                    }
                }
                continue
            }
            if (method.nameAsString !in setOf("render", "renderBackground", "keyPressed")) continue
            if (method in inputHandlers) continue
            val resolved = method.resolve()
            val ancestors = resolved.declaringType().allAncestors.map { it.qualifiedName }
            val isScreen = "net.minecraft.client.gui.screens.Screen" in ancestors
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            extractionName(resolved)?.let { target -> actions += { method.setName(target) } }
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
            }
        }
        // Calls bound to a renamed source declaration follow it; SDK/external Screen super.render/renderBackground also follow.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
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
