package com.modporter.rules.backport

import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/**
 * Pure source planning, not an artifact authority. Only the existing immutable categorized
 * datagen profile may emit this pair. No source marker can activate it.
 */
internal object Forge1192ShapedProviderHandoff {
    private const val pack = "net.minecraft.data.PackOutput"
    private const val recipe = "net.minecraft.data.recipes"
    private const val gather = "net.minecraftforge.data.event.GatherDataEvent"
    private const val item = "net.minecraft.world.level.ItemLike"
    private val required = setOf("$recipe.RecipeCategory", "$recipe.ShapedRecipeBuilder", "net.minecraft.world.item.Items")

    data class Plan(val provider: Path, val factory: String, val output: Map<Path, String>)

    // A direct leaf and its only launcher must cross the PackOutput boundary together.
    fun candidate(provider: String, other: String): Boolean =
        pack in provider && "$recipe.RecipeProvider" in provider && pack in other && gather in other

    fun plan(java: Path, originals: Map<Path, String>): Plan? {
        val edge = Forge1192RecipeProviderEdge.close(java, originals, required, item) ?: return null
        val (leaf, method, consumer) = edge
        val locals = mutableSetOf<String>()
        var shaped = 0
        for (statement in method.body.orElse(null)?.statements ?: return null) {
            val expr = (statement as? ExpressionStmt)?.expression ?: return null
            if (expr is VariableDeclarationExpr) {
                val variable = expr.variables.singleOrNull() ?: return null
                if (variable.typeAsString != "ItemLike" || leaf.unit.imports.none { it.nameAsString == item } ||
                    !itemField(variable.initializer.orElse(null)) || !locals.add(variable.nameAsString)) return null
            } else {
                if (!closedSave(expr, consumer.nameAsString, locals)) return null
                shaped++
            }
        }
        if (shaped == 0) return null
        val bound = Forge1192CategorizedCraftingRule.rewrite(leaf.text, emptySet()) ?: return null
        if (bound.shaped != shaped || bound.shapeless != 0) return null
        val adapted = Forge1192RecipeProviderEdge.parse(java, leaf.file, bound.java) ?: return null
        // Native 1.20.1 ShapedRecipeBuilder exclusively uses Advancement.Builder.recipeAdvancement()
        // (telemetry=false). 43.5 exposes the exact per-recipe writer hook but omits the field.
        // No external, custom, or subclass-produced advancement is admitted by this plan.
        val writer = """
            @Override
                protected void saveAdvancement(net.minecraft.data.CachedOutput cache,
                        com.google.gson.JsonObject advancement, java.nio.file.Path path) {
                    if (!advancement.has("sends_telemetry_event")) {
                        advancement.addProperty("sends_telemetry_event", false);
                    }
                    super.saveAdvancement(cache, advancement, path);
                }

                @Override
        """.trimIndent().let { if ("\r\n" in adapted.text) it.replace("\n", "\r\n") else it }
        val edits = listOf(adapted.type.methods.single().annotations.single() to writer)
        val output = Forge1192RecipeProviderEdge.emit(java, edge, adapted, edits) ?: return null
        return Plan(leaf.file, bound.java, output)
    }

    private fun itemField(value: Expression?): Boolean = value is FieldAccessExpr &&
        (value.scope as? NameExpr)?.nameAsString == "Items"

    private fun closedSave(expr: Expression, consumer: String, locals: Set<String>): Boolean {
        val save = expr as? MethodCallExpr ?: return false
        if (save.nameAsString != "save" || save.typeArguments.isPresent || save.arguments.size !in 1..2 ||
            (save.arguments.first() as? NameExpr)?.nameAsString != consumer ||
            (save.arguments.size == 2 && !save.arguments[1].isStringLiteralExpr)) return false
        fun item(expr: Expression) = itemField(expr) || (expr as? NameExpr)?.nameAsString in locals
        var step = save
        val seen = mutableSetOf<String>()
        while (true) {
            step = step.scope.orElse(null) as? MethodCallExpr ?: return false
            if (step.typeArguments.isPresent) return false
            val args = step.arguments
            when (step.nameAsString) {
                "shaped" -> return step.scope.orElse(null)?.toString() == "ShapedRecipeBuilder" &&
                    args.size in 2..3 && item(args[1]) && (args.size == 2 || args[2].isIntegerLiteralExpr) &&
                    seen.containsAll(setOf("pattern", "define", "unlockedBy"))
                "pattern", "group" -> if (args.singleOrNull()?.isStringLiteralExpr != true) return false
                "define" -> if (args.size != 2 || !args[0].isCharLiteralExpr || !item(args[1])) return false
                "unlockedBy" -> {
                    if (args.size != 2 || !args[0].isStringLiteralExpr) return false
                    val has = args[1] as? MethodCallExpr ?: return false
                    if (has.nameAsString != "has" || has.scope.isPresent || has.typeArguments.isPresent ||
                        has.arguments.size != 1 || !item(has.arguments[0])) return false
                }
                else -> return false
            }
            seen += step.nameAsString
        }
    }
}
