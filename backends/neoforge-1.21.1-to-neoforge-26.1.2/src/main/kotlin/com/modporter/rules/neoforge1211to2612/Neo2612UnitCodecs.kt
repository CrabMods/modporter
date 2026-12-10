package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** DFU 9 removed Codec.unit and its MapCodec replacement encodes compressed values as maps. */
internal class Neo2612UnitCodecs(private val project: Path) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.codecs" }
    private val helper by lazy { "$pkg.LegacyUnitCodec" }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "unit" || call.arguments.size != 1) continue
            val resolved = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(CODEC), types)) continue
                throw failure
            }
            if (resolved.declaringType().qualifiedName != CODEC || !resolved.isStatic) continue
            require(call.scope.isEmpty || codecType(call.scope.orElseThrow(), types)) {
                "Codec.unit qualifier needs evaluation-preserving transport: $call"
            }
            actions += { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "unit") continue
            val scope = reference.scope as? TypeExpr ?: continue
            if (scope.type.asString().substringAfterLast('.') != "Codec") continue
            val owner = Neo2612Resolution.referenceScope(scope, types)
            if (!owner.isReferenceType || owner.asReferenceType().qualifiedName != CODEC) continue
            actions += { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper))) }
        }
        if (actions.isNotEmpty()) {
            require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "Legacy unit codec target package is shadowed by a source value"
            }
            used = true
        }
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString == "$CODEC.unit" }) {
            actions += { imported.remove() }
        }
        return actions
    }

    private fun codecType(scope: Expression, types: TypeSolver): Boolean {
        val context = JavaParserFactory.getContext(scope, types)
        val name = scope.toString()
        if (context.solveSymbol(name.substringBefore('.')).isSolved) return false
        val type = context.solveType(name)
        return type.isSolved && type.correspondingDeclaration.qualifiedName == CODEC
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyUnitCodec.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyUnitCodec.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    private companion object {
        const val CODEC = "com.mojang.serialization.Codec"
    }
}
