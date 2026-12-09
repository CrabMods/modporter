package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** The legacy integer constructor and accessor on the native 26.1.2 data component. */
internal class Neo2612CustomModelData(private val project: Path) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items" }
    private val helper by lazy { "$pkg.LegacyCustomModelData" }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        fun invocation(name: String, argument: Expression) =
            MethodCallExpr(StaticJavaParser.parseExpression(helper), name, NodeList(argument))

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 1 || creation.type.nameAsString != "CustomModelData") continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != OWNER) continue
            actions += {
                val replacement = invocation("create", creation.getArgument(0))
                creation.replace(replacement)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "value" || call.arguments.isNotEmpty() || call.scope.isEmpty) continue
            val scope = call.scope.orElseThrow()
            if (runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull() != OWNER) continue
            actions += {
                val replacement = invocation("value", call.scope.orElseThrow())
                call.replace(replacement)
            }
        }
        if (actions.isNotEmpty()) {
            require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "Legacy CustomModelData target package is shadowed by a source value"
            }
            used = true
        }
        return actions
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyCustomModelData.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCustomModelData.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    companion object {
        const val OWNER = "net.minecraft.world.item.component.CustomModelData"
    }
}
