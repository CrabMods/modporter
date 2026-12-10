package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Retain font-scaled indentation when Catnip's target builder no longer supplies the goggles helper. */
internal class Neo2612CatnipGoggleText(private val project: Path, private val enabled: Boolean) {
    private val owner by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Catnip goggle text helper requires a mod_id or rootProject.name"
        }
    }
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) ?: owner }
    private val target by lazy { "com.modporter.generated.$owner.v2612.client.gui.LegacyCatnipGoggleText" }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        if (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) == LANG_BUILDER) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "forGoggles" || call.scope.isEmpty || call.arguments.size !in 1..2) continue
            val source = Neo2612Resolution.method(call, types)
            if (source.declaringType().qualifiedName != LANG_BUILDER) continue
            require(!source.isStatic && source.returnType.isVoid) { "Unexpected bound goggle presentation call: $call" }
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
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCatnipGoggleText.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", target.substringBeforeLast('.'))
            .replace("@MODID@", modId)
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val LANG_BUILDER = "net.createmod.catnip.lang.LangBuilder"
    }
}
