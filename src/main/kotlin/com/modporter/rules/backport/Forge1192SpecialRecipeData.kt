package com.modporter.rules.backport

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/**
 * SpecialRecipeBuilder is not a shaped/shapeless recipe. Its native 1.20.1 result
 * always serializes CraftingBookCategory.MISC, whereas its 1.19.2 result writes
 * no recipe fields. Keep the original builder and serializer lookup; decorate
 * only its callback, only before the stock RecipeProvider consumes that result.
 * No categorized runtime import, artifact installation or serializer substitution.
 */
internal object Forge1192SpecialRecipeData {
    private const val special = "net.minecraft.data.recipes.SpecialRecipeBuilder"
    private const val serializers = "net.minecraft.world.item.crafting.RecipeSerializer"
    // Intersection for which the 1.19.2 field really is SimpleRecipeSerializer,
    // with the same registered name and a native special result on both sides.
    private val common = setOf("ARMOR_DYE", "BOOK_CLONING", "MAP_CLONING", "MAP_EXTENDING",
        "FIREWORK_ROCKET", "FIREWORK_STAR", "FIREWORK_STAR_FADE", "TIPPED_ARROW",
        "BANNER_DUPLICATE", "SHIELD_DECORATION", "SHULKER_BOX_COLORING", "SUSPICIOUS_STEW", "REPAIR_ITEM")
    private val resource = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")

    fun acceptedId(id: String) = resource.matches(id) &&
        id.split(':', '/').none { it.isEmpty() || it == "." || it == ".." }

    fun plan(java: Path, sources: Map<Path, String>): Map<Path, String>? {
        if (sources.size != 2 || sources.values.none { special in it }) return null
        val edge = Forge1192RecipeProviderEdge.close(java, sources, setOf(special, serializers)) ?: return null
        val (leaf, method, consumer) = edge
        val used = mutableSetOf<String>()
        val edits = mutableListOf<Pair<Node, String>>()
        for (statement in method.body.orElse(null)?.statements ?: return null) {
            val save = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            if (save.nameAsString != "save" || save.arguments.size != 2 || save.typeArguments.isPresent) return null
            val output = save.arguments[0] as? NameExpr ?: return null
            if (output.nameAsString != consumer.nameAsString) return null
            val id = (save.arguments[1] as? StringLiteralExpr)?.value ?: return null
            if (!acceptedId(id) || !used.add(id)) return null
            val start = save.scope.orElse(null) as? MethodCallExpr ?: return null
            if (start.nameAsString != "special" || start.typeArguments.isPresent ||
                (start.scope.orElse(null) as? NameExpr)?.nameAsString != "SpecialRecipeBuilder") return null
            val field = start.arguments.singleOrNull() as? FieldAccessExpr ?: return null
            if ((field.scope as? NameExpr)?.nameAsString != "RecipeSerializer" || field.nameAsString !in common)
                return null
            edits += output to "modporterSpecial($output)"
        }
        if (edits.isEmpty()) return null
        edits += method.annotations.single() to adapter(leaf.text)
        return Forge1192RecipeProviderEdge.emit(java, edge, leaf, edits)
    }

    fun adapter(source: String, qualifySerializer: Boolean = false): String {
        val adapter = """
            private static Consumer<FinishedRecipe> modporterSpecial(Consumer<FinishedRecipe> sink) {
                    return original -> sink.accept(new FinishedRecipe() {
                        @Override public void serializeRecipeData(com.google.gson.JsonObject data) {
                            original.serializeRecipeData(data);
                            data.addProperty("category", "misc");
                        }
                        @Override public net.minecraft.resources.ResourceLocation getId() { return original.getId(); }
                        @Override public RecipeSerializer<?> getType() { return original.getType(); }
                        @Override public com.google.gson.JsonObject serializeAdvancement() {
                            return original.serializeAdvancement();
                        }
                        @Override public net.minecraft.resources.ResourceLocation getAdvancementId() {
                            return original.getAdvancementId();
                        }
                    });
                }

                @Override
        """.trimIndent()
        val names = if (qualifySerializer)
            adapter.replace("public RecipeSerializer<?>", "public net.minecraft.world.item.crafting.RecipeSerializer<?>")
        else adapter
        return if ("\r\n" in source) names.replace("\n", "\r\n") else names
    }

    /** A synthetic second Java root, a linked edge, or an extra producer is not a closed pair. */
    fun closedRoot(root: Path): Boolean = Forge1192JavaSources.closedRoot(root)
}
