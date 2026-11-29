package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** Legacy recipe strings keep their original types, escape rules and parse failures. */
internal class Neo2612RecipeSnbt {
    private var helperPackage: String? = null

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val importedMethod = unit.imports.singleOrNull { it.isStatic && !it.isAsterisk && it.nameAsString == "$PARSER.parseTag" }
        val staticImport = importedMethod != null || unit.imports.any { it.isStatic && it.isAsterisk && it.nameAsString == PARSER }
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "parseTag" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null)
            if (scope == null && !staticImport || scope != null && scope.toString() !in PARSER_NAMES) continue
            val method = Neo2612Resolution.method(call, types)
            if (!method.isStatic || method.declaringType().qualifiedName != PARSER) continue
            require(method.getParam(0).type.describe() == "java.lang.String")
            if (scope != null) requireTypeName(scope, types)
            val helper = helper(project)
            actions += { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "parseTag" || reference.scope.toString() !in PARSER_NAMES) continue
            val method = reference.resolve()
            if (!method.isStatic || method.declaringType().qualifiedName != PARSER) continue
            require(method.numberOfParams == 1 && method.getParam(0).type.describe() == "java.lang.String")
            requireTypeName(reference.scope, types)
            val helper = helper(project)
            actions += { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper))) }
        }
        if (actions.isEmpty()) return emptyList()
        return actions + {
            // Other members or declarations can still use the ordinary or on-demand import.
            if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "TagParser" } &&
                unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "TagParser" }) {
                unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == PARSER }
            }
            if (unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "parseTag" && it.scope.isEmpty }) {
                importedMethod?.remove()
            }
        }
    }

    private fun requireTypeName(scope: Expression, types: TypeSolver) {
        require(!JavaParserFactory.getContext(scope, types).solveSymbol(scope.toString().substringBefore('.')).isSolved) {
            "Legacy TagParser uses an evaluated qualifier: $scope"
        }
    }

    private fun helper(project: Path): String {
        val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Legacy SNBT needs an owning mod id" }
        val pkg = "com.modporter.generated.$mod.v2612.nbt"
        helperPackage = pkg
        return "$pkg.LegacyRecipeSnbt"
    }

    fun generated(project: Path): Map<Path, String> {
        val pkg = helperPackage ?: return emptyMap()
        val root = project.resolve("src/main/java/" + pkg.replace('.', '/'))
        return mapOf(
            root.resolve("LegacyRecipeSnbt.java") to template("LegacyRecipeSnbt").replace("@PACKAGE@", pkg),
            root.resolve("LegacySnbtGrammar.java") to template("LegacySnbtGrammar").replace(
                "package com.modporter.rules.neoforge1211to2612.snbt;", "package $pkg;"
            )
        )
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }

    private companion object {
        const val PARSER = "net.minecraft.nbt.TagParser"
        val PARSER_NAMES = setOf("TagParser", PARSER)
    }
}
