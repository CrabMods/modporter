package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Preserve output-only ingredients for optional mods whose items are absent during datagen. */
internal class Neo2612LegacyDatagenIngredient(private val project: Path) {
    private companion object {
        const val INGREDIENT_VALUE = "net.minecraft.world.item.crafting.Ingredient.Value"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val className = type.nameAsString

        val isDatagenIngredient = type.implementedTypes.any {
            it.asString() == "Ingredient.Value" ||
                runCatching { it.resolve().asReferenceType().qualifiedName == INGREDIENT_VALUE }.getOrDefault(false)
        } && type.getFieldByName("MAP_CODEC").isPresent &&
            type.getMethodsByName("of").any {
                it.isStatic && it.parameters.size == 2 && it.getParameter(1).typeAsString == "String" &&
                    it.typeAsString.substringAfterLast('.') == "Ingredient"
            }

        if (isDatagenIngredient) {
            val ofMethod = type.getMethodsByName("of").first {
                it.isStatic && it.parameters.size == 2 && it.getParameter(1).typeAsString == "String"
            }
            val modSimple = ofMethod.getParameter(0).typeAsString
            val modFqn = unit.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$modSimple") }?.nameAsString
                ?: runCatching { ofMethod.getParameter(0).type.resolve().describe() }.getOrNull()
                ?: "$pkg.$modSimple"
            val template = readTemplate("LegacyDatagenIngredient")
                .replace("@PKG@", pkg)
                .replace("@CLASS@", className)
                .replace("@DATAGEN_MOD_FQN@", modFqn)
                .replace("@DATAGEN_MOD_SIMPLE@", modSimple)
            return replaceUnit(unit, type, template)
        }

        val isIngredientMixin = type.annotations.any {
            it.nameAsString.substringAfterLast('.') == "Mixin" &&
                it.findAll(ClassExpr::class.java).any { c ->
                    c.type.asString() == "Ingredient.Value" ||
                        runCatching { c.type.resolve().describe() == INGREDIENT_VALUE }.getOrDefault(false)
                }
        } && type.findAll(MethodCallExpr::class.java).any { it.nameAsString == "mapEither" && it.arguments.size == 2 }

        if (isIngredientMixin) {
            val mapEitherCall = type.findAll(MethodCallExpr::class.java).first { it.nameAsString == "mapEither" && it.arguments.size == 2 }
            val mapCodecArg = mapEitherCall.getArgument(0) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return emptyList()
            val ingSimple = mapCodecArg.scope.toString().substringAfterLast('.')
            val ingFqn = unit.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$ingSimple") }?.nameAsString
                ?: "$pkg.$ingSimple"
            val template = readTemplate("LegacyDatagenIngredientMixin")
                .replace("@MIXIN_PKG@", pkg)
                .replace("@MIXIN_CLASS@", className)
                .replace("@INGREDIENT_FQN@", ingFqn)
                .replace("@INGREDIENT_SIMPLE@", ingSimple)
            return replaceUnit(unit, type, template)
        }

        return emptyList()
    }

    private fun readTemplate(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }

    private fun replaceUnit(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, rendered: String): List<() -> Unit> {
        val revision = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            .parse(rendered).result.orElseThrow()
        return listOf({
            unit.setImports(revision.imports)
            check(type.replace(revision.getType(0)))
        })
    }
}
