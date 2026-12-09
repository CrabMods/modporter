package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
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
        fun add(site: Node, edit: () -> Unit) {
            require(!JavaParserFactory.getContext(site, types).solveSymbol("com").isSolved) {
                "Legacy CustomModelData target package is shadowed by a source value: $site"
            }
            actions += edit
        }

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 1 || creation.type.nameAsString != "CustomModelData") continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != OWNER) continue
            add(creation) {
                val replacement = invocation("create", creation.getArgument(0))
                creation.replace(replacement)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "value" || call.arguments.isNotEmpty() || call.scope.isEmpty) continue
            val scope = call.scope.orElseThrow()
            if (runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull() != OWNER) continue
            add(call) {
                val replacement = invocation("value", call.scope.orElseThrow())
                call.replace(replacement)
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in setOf("new", "value")) continue
            val scope = reference.scope
            val owner = runCatching { Neo2612Resolution.referenceScope(scope, types).describe() }.getOrNull()
            if (owner != OWNER) continue
            require(scope is TypeExpr) { "A bound CustomModelData accessor must keep its receiver evaluation: $reference" }
            add(reference) {
                val target = if (reference.identifier == "new") "create" else reference.identifier
                check(reference.replace(StaticJavaParser.parseExpression("$helper::$target")))
            }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in FIELDS ||
                runCatching { field.resolve().asField().declaringType().qualifiedName }.getOrNull() != OWNER) continue
            val scope = JavaParserFactory.getContext(field.scope, types)
            val qualifier = field.scope.toString()
            require(!scope.solveSymbol(qualifier.substringBefore('.')).isSolved &&
                scope.solveType(qualifier).let { it.isSolved && it.correspondingDeclaration.qualifiedName == OWNER }) {
                "CustomModelData static field qualifier has evaluation effects: $field"
            }
            add(field) { field.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        val staticImports = unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == OWNER &&
            it.nameAsString.substringAfterLast('.') in FIELDS }
        for (imported in staticImports) {
            actions += { imported.setName("$helper.${imported.nameAsString.substringAfterLast('.')}") }
        }
        if (unit.imports.any { it.isStatic && it.isAsterisk && it.nameAsString == OWNER }) {
            for (name in unit.findAll(NameExpr::class.java)) {
                if (name.nameAsString !in FIELDS ||
                    runCatching { name.resolve().asField().declaringType().qualifiedName }.getOrNull() != OWNER) continue
                add(name) { name.replace(FieldAccessExpr(StaticJavaParser.parseExpression(helper), name.nameAsString)) }
            }
        }
        if (actions.isNotEmpty()) used = true
        return actions
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyCustomModelData.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCustomModelData.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    companion object {
        const val OWNER = "net.minecraft.world.item.component.CustomModelData"
        private val FIELDS = setOf("DEFAULT", "CODEC", "STREAM_CODEC")
    }
}
