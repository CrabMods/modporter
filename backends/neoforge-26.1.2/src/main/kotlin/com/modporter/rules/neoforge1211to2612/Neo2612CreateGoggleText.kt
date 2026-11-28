package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Retain Create's font-scaled indentation when Catnip's target builder no longer supplies the goggles helper. */
internal class Neo2612CreateGoggleText(private val project: Path, private val enabled: Boolean) {
    private val target = "com.modporter.generated.create.v2612.client.gui.LegacyCreateGoggleText"
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "forGoggles" || call.scope.isEmpty || call.arguments.size !in 1..2) continue
            val source = Neo2612Resolution.method(call, types)
            if (source.declaringType().qualifiedName != "net.createmod.catnip.lang.LangBuilder") continue
            require(!source.isStatic && source.returnType.isVoid) { "Create changed a bound goggle presentation call: $call" }
            actions += {
                val builder = call.scope.orElseThrow()
                val inputs = call.arguments.toList()
                val helper = MethodCallExpr(StaticJavaParser.parseExpression(target), "forGoggles")
                check(call.replace(helper))
                helper.addArgument(builder)
                inputs.forEach { helper.addArgument(it) }
            }
        }
        if (actions.isNotEmpty()) used = true
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateGoggleText.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }
}
