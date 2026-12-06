package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import java.nio.file.Path

/** Preserve Create's output-only ingredients for optional mods whose items are absent during datagen. */
internal class Neo2612CreateDatagenIngredient(private val project: Path) {
    private val source = Neo2612CreateSourceSnapshot()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val type = unit.types.singleOrNull() ?: return emptyList()
        val owner = type.fullyQualifiedName.orElse(null)
        val names = when (owner) {
            "com.simibubi.create.foundation.data.SimpleDatagenIngredient" -> "CreateDatagenIngredient"
            "com.simibubi.create.foundation.mixin.ModporterDatagenIngredientValueMixin" -> "CreateDatagenIngredientMixin"
            else -> return emptyList()
        }
        if (!source.matches(project)) return emptyList()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$names.java.template"))
            .bufferedReader().use { it.readText() }
        val revision = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            .parse(template).result.orElseThrow()
        require(revision.getType(0).fullyQualifiedName.orElse(null) == owner) { "Create optional ingredient changed source owner" }
        return listOf({
            unit.setImports(revision.imports)
            check(type.replace(revision.getType(0)))
        })
    }
}
