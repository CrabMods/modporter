package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Keep the level-aware animation clock, including Ponder tick and partial-tick paths. */
internal class Neo2612LegacyAnimationClock(private val project: Path, private val enabled: Boolean) {
    private val target by lazy {
        "com.modporter.generated.${Neo2612ModMetadata.supportOwner(project)}.v2612.client.render.LegacyAnimationClock"
    }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("getTicks", "getPartialTicks", "getRenderTime") || call.arguments.size != 1 ||
                call.scope.orElse(null)?.toString() !in setOf("AnimationTickHolder", SOURCE)) continue
            val method = Neo2612Resolution.method(call, types)
            if (method.declaringType().qualifiedName != SOURCE || method.getParam(0).type.describe() != "net.minecraft.world.level.LevelAccessor") continue
            require(method.isStatic) { "Bound level animation call must be static: $call" }
            actions += { call.setScope(StaticJavaParser.parseExpression(target)) }
        }
        if (actions.isNotEmpty()) used = true
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyAnimationClock.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.animation.AnimationTickHolder"
    }
}
