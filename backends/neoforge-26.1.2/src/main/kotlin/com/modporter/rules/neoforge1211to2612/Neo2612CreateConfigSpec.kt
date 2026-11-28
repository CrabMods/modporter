package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import java.nio.file.Path

/** Bind Create's legacy config DSL to the target NeoForge config builder without changing its paths or defaults. */
internal class Neo2612CreateConfigSpec(private val project: Path, private val enabled: Boolean) {
    private val target = "com.modporter.generated.create.v2612.config.ConfigBase"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (imported in unit.imports.filter { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") }) {
            val mapped = target + imported.nameAsString.removePrefix(SOURCE)
            actions += { imported.setName(mapped) }
        }
        val configAnnotations = unit.imports.singleOrNull {
            it.nameAsString == "net.createmod.catnip.config.ui.ConfigAnnotations"
        }
        if (configAnnotations != null) {
            val flags = unit.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "asComment" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == "ConfigAnnotations.IntDisplay.HEX"
            }
            require(flags.size == 3) { "Create changed the exact hex-display comment uses" }
            actions += {
                flags.forEach { check(it.replace(StringLiteralExpr("[@cui:IntDisplay:#]"))) }
                configAnnotations.remove()
            }
        }
        if (actions.isNotEmpty()) used = true
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/CreateConfigBase.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to text)
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.config.ConfigBase"
    }
}
