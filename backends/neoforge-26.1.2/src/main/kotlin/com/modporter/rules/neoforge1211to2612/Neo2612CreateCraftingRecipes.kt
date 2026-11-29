package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt

/** Native recipe constructors, codecs, and displays for the audited Create snapshot. */
internal class Neo2612CreateCraftingRecipes(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (owner.fullyQualifiedName.orElse("")) {
            "com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe" -> listOf(mechanical(owner))
            "com.simibubi.create.content.processing.recipe.ProcessingRecipe" -> listOf(processingRegistry(owner))
            "com.simibubi.create.foundation.recipe.DummyCraftingContainer" -> listOf(dummyContents(unit, owner))
            "com.simibubi.create.compat.jei.ToolboxColoringRecipeMaker" -> listOf(toolbox(owner))
            "com.simibubi.create.compat.jei.category.BlockCuttingCategory" -> listOf(condensed(owner))
            "com.simibubi.create.foundation.data.recipe.LogStrippingFakeRecipes" -> listOf(stripping(owner))
            else -> emptyList()
        }
    }

    private fun mechanical(owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.extendedTypes.single().nameAsString == "ShapedRecipe")
        val pattern = owner.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ShapedRecipePattern" }
        require(pattern.arguments.map(Any::toString) ==
            listOf("recipeWidthIn", "recipeHeightIn", "recipeItemsIn", "java.util.Optional.empty()"))
        val constructor = owner.findAll(ExplicitConstructorInvocationStmt::class.java).single { !it.isThis }
        require(constructor.arguments.map(Any::toString) == listOf("groupIn", "category", "pattern", "recipeOutputIn"))
        val group = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getGroup" && it.scope.orElseThrow().toString() == "recipe"
        }
        val mapCodec = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "codec" && it.scope.orElse(null)?.toString() == "RecipeSerializer.SHAPED_RECIPE"
        }
        val wireCodecs = owner.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString == "STREAM_CODEC" && it.scope.toString() == "ShapedRecipe.Serializer"
        }
        require(wireCodecs.size == 2)
        return {
            pattern.setArgument(2, expression("recipeItemsIn.stream().map(ingredient -> $EMPTY.isEmpty(ingredient) " +
                "? java.util.Optional.<Ingredient>empty() : java.util.Optional.of(ingredient)).toList()"))
            constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            constructor.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(category, groupIn)"))
            constructor.setArgument(3, expression("$TEMPLATE.fromNonEmptyStack(recipeOutputIn)"))
            group.setName("group")
            owner.getMethodsByName("getType").single().setType("RecipeType<$CRAFTING.CraftingRecipe>")
            // The erased method still returns Create's registered serializer, while the native base fixes its generic bound.
            owner.getMethodsByName("getSerializer").single().setType("RecipeSerializer<ShapedRecipe>")
            check(mapCodec.replace(expression("ShapedRecipe.MAP_CODEC")))
            wireCodecs.forEach { it.setScope(NameExpr("ShapedRecipe")) }
        }
    }

    private fun processingRegistry(owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.typeParameters.single().nameAsString == "T")
        val bindings = listOf("getSerializer" to "serializer", "getType" to "type").map { (name, field) ->
            val getter = owner.getMethodsByName(name).single()
            val value = getter.body.orElseThrow().statements.single().asReturnStmt()
            require(getter.parameters.isEmpty() && value.expression.orElseThrow().toString() == field &&
                owner.getFieldByName(field).orElseThrow().variables.single().typeAsString == "${getter.typeAsString}")
            getter to value
        }
        return {
            // The registry metadata is shared across processing recipes. The target getter bounds its generic
            // return by the same recipe input T, with the erased registered serializer and type kept intact.
            for ((getter, value) in bindings) {
                val target = "${getter.typeAsString.substringBefore('<')}<? extends $CRAFTING.Recipe<T>>"
                getter.addAnnotation(StaticJavaParser.parseAnnotation("@SuppressWarnings(\"unchecked\")"))
                value.setExpression(CastExpr(StaticJavaParser.parseType(target), value.expression.orElseThrow().clone()))
            }
        }
    }

    private fun dummyContents(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val source = "net.minecraft.world.entity.player.StackedContents"
        val target = "net.minecraft.world.entity.player.StackedItemContents"
        val fill = owner.getMethodsByName("fillStackedContents").single()
        val parameter = fill.parameters.single()
        require(owner.extendedTypes.single().nameAsString == "TransientCraftingContainer" &&
            parameter.type.resolve().describe() == source && fill.body.orElseThrow().statements.isEmpty())
        val imported = unit.imports.single { it.nameAsString == source }
        return { parameter.setType(target); check(imported.remove()) }
    }

    private fun toolbox(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val recipe = owner.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ShapelessRecipe" }
        require(recipe.arguments.map(Any::toString) == listOf("group", "CraftingBookCategory.MISC", "output", "inputs"))
        val dye = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "byColor" && it.scope.orElseThrow().toString() == "DyeItem" &&
                it.arguments.map(Any::toString) == listOf("color")
        }
        return {
            recipe.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            recipe.setArgument(1, expression("new $CRAFTING.CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, group)"))
            recipe.setArgument(2, expression("$TEMPLATE.fromNonEmptyStack(output)"))
            check(dye.replace(expression("(DyeItem) net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(" +
                "net.minecraft.resources.Identifier.withDefaultNamespace(color.getSerializedName() + \"_dye\"))")))
        }
    }

    private fun condensed(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val display = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "CondensedBlockCuttingRecipe" }
        val constructor = display.findAll(ExplicitConstructorInvocationStmt::class.java).single()
        require(display.extendedTypes.single().nameAsString == "StonecutterRecipe" && !constructor.isThis &&
            constructor.arguments.map(Any::toString) == listOf("\"\"", "ingredient", "ItemStack.EMPTY"))
        return {
            constructor.setArgument(0, expression("new $CRAFTING.Recipe.CommonInfo(true)"))
            // This JEI-only grouping has multiple previews and an empty single result.
            constructor.setArgument(2, NullLiteralExpr())
            display.addMember(StaticJavaParser.parseMethodDeclaration(
                "@Override public ItemStack assemble($CRAFTING.SingleRecipeInput input) { return ItemStack.EMPTY; }"))
            display.addMember(StaticJavaParser.parseMethodDeclaration(
                "@Override public $CRAFTING.display.SlotDisplay resultDisplay() { return $CRAFTING.display.SlotDisplay.Empty.INSTANCE; }"))
        }
    }

    private fun stripping(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val tooltip = owner.findAll(MethodCallExpr::class.java).single { it.nameAsString == "withTooltip" }
        val call = tooltip.parentNode.orElseThrow() as MethodCallExpr
        require(call.nameAsString == "set" && call.scope.orElseThrow().toString() == "axe" &&
            call.getArgument(0).toString() == "DataComponents.ATTRIBUTE_MODIFIERS" &&
            tooltip.arguments.map(Any::toString) == listOf("false"))
        return {
            call.setArgument(0, expression("DataComponents.TOOLTIP_DISPLAY"))
            call.setArgument(1, expression("axe.getOrDefault(DataComponents.TOOLTIP_DISPLAY, " +
                "net.minecraft.world.item.component.TooltipDisplay.DEFAULT).withHidden(DataComponents.ATTRIBUTE_MODIFIERS, true)"))
        }
    }

    private fun expression(source: String): Expression = StaticJavaParser.parseExpression(source)

    private companion object {
        const val CRAFTING = "net.minecraft.world.item.crafting"
        const val TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"
        const val EMPTY = "com.modporter.generated.create.v2612.recipes.LegacyEmptyIngredient"
    }
}
