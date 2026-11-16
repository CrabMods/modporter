package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.NameExpr

/** Preserve the source handler body while adapting the target render and input entry points. */
internal object Neo2612ScreenContracts {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in setOf("render", "renderBackground", "keyPressed")) continue
            val resolved = method.resolve()
            val ancestors = resolved.declaringType().allAncestors.map { it.qualifiedName }
            val isScreen = "net.minecraft.client.gui.screens.Screen" in ancestors
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            if ((isScreen || "net.minecraft.client.gui.components.Renderable" in ancestors) &&
                method.nameAsString in setOf("render", "renderBackground") &&
                parameters == listOf("net.minecraft.client.gui.GuiGraphics", "int", "int", "float") && resolved.returnType.isVoid) {
                val target = if (method.nameAsString == "render") "extractRenderState" else "extractBackground"
                actions += { method.setName(target) }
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
            }
        }
        return actions
    }
}
