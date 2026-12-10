package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/** Stable fox enum values and the old public rabbit variant setter, now private with the same native body. */
internal class Neo2612AnimalVariants(private val project: Path, private val types: TypeSolver,
    private val widenings: Neo2612AccessWidenings) {
    private var fox = false
    private var rabbit = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (field in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in setOf("RED", "SNOW") }) {
            val value = runCatching { field.resolve() }.getOrNull() ?: continue
            if (!value.isEnumConstant || value.type.describe() != FOX_TYPE) continue
            val scope = field.scope
            val context = JavaParserFactory.getContext(scope, types)
            require((scope is NameExpr || scope is FieldAccessExpr) &&
                !context.solveSymbol(scope.toString().substringBefore('.')).isSolved &&
                context.solveType(scope.toString()).let { it.isSolved && it.correspondingDeclaration.qualifiedName == FOX_TYPE }) {
                "Fox enum constant read through a value needs evaluation-preserving transport: $field"
            }
            require(!context.solveSymbol("net").isSolved) { "Fox target package is shadowed by a source value: $field" }
            fox = true
            actions += { field.replace(StaticJavaParser.parseExpression("$FOX_VARIANT.${value.name}")) }
        }
        fun setter(method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration): Boolean {
            if (method.isStatic || method.name != "setVariant" || method.numberOfParams != 1 || method.returnType.describe() != "void" ||
                method.getParam(0).type.describe() != "$RABBIT.Variant") return false
            val owner = method.declaringType()
            return owner.qualifiedName == RABBIT || owner.allAncestors.any { it.qualifiedName == RABBIT }
        }
        val needed = unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setVariant" &&
            runCatching { setter(Neo2612Resolution.method(it, types)) }.getOrDefault(false) } ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "setVariant" && runCatching { setter(it.resolve()) }.getOrDefault(false) } ||
            unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "setVariant" && runCatching { setter(it.resolve()) }.getOrDefault(false) }
        if (needed) {
            rabbit = true
            widenings.record(project, Neo2612AccessWidenings.Entry(
                "public net.minecraft.world.entity.animal.rabbit.Rabbit setVariant(Lnet/minecraft/world/entity/animal/rabbit/Rabbit\$Variant;)V",
                "restore the public 1.21.1 variant setter and source virtual overrides; the 26.1.2 private method has the source state/evil-goal body"
            ))
        }
        return actions
    }

    fun notes(): List<ReportNote> = buildList {
        if (fox) add(ReportNote("Fox variant enum", "Fox.Type RED/SNOW become Fox.Variant RED/SNOW with the same ids 0/1, order and serialized names red/snow. " +
            "Fox.java source sha256 89281ff1bd6a5304c7ef8631ab8463e07fdfe5cf452ef69cac385e3837fa54e5; target 1b75ceb904dff95589b52250b5d4a0de1e17abce72256ef7231431f8e82eacf2."))
        if (rabbit) add(ReportNote("Rabbit variant setter", "The target private setVariant method regains source public visibility, retaining its state update and native evil-goal body as well as project virtual overrides. " +
            "Rabbit.java source sha256 81916897b653794d9d084bd0a10f931a30907963158864ead3be0fd3afc75d4f; target 21eaea25312350015eae814447a66f00a5b8d3206a94483aa28ff87fcfc34dbd. " +
            "Target SDK recompilation and native variant/save behavior remain acceptance gates."))
    }

    companion object {
        private const val FOX_TYPE = "net.minecraft.world.entity.animal.Fox.Type"
        private const val FOX_VARIANT = "net.minecraft.world.entity.animal.fox.Fox.Variant"
        private const val RABBIT = "net.minecraft.world.entity.animal.Rabbit"
        val names = listOf(FOX_TYPE, RABBIT, "setVariant")
    }
}
