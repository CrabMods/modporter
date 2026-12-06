package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.stmt.ReturnStmt

/** Move Create's category, transfer, and subtype callbacks onto the pinned 26.1.2 JEI API. */
internal class Neo2612CreateJeiCallbacks(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val qualified = owner.fullyQualifiedName.orElse(null) ?: return emptyList()
        if (!qualified.startsWith("$PACKAGE.")) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (qualified.startsWith("$PACKAGE.category.")) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!isCategoryDraw(method)) continue
                val parents = method.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "draw" && it.arguments.size == 5 && it.scope.orElse(null)?.isSuperExpr == true
                }
                actions += {
                    method.setName(DRAW_CONTENTS)
                    parents.forEach { it.setName(DRAW_CONTENTS) }
                }
            }
        }
        when (qualified) {
            "$PACKAGE.category.CreateRecipeCategory" -> actions += categoryBounds(owner)
            "$PACKAGE.category.SequencedAssemblyCategory" -> actions += assemblyTooltip(owner)
            "$PACKAGE.category.BasinCategory" -> {
                val station = unit.findAll(FieldAccessExpr::class.java).single {
                    it.nameAsString == "CATALYST" && it.scope.toString() == "RecipeIngredientRole"
                }
                actions += { station.setName("CRAFTING_STATION") }
            }
            "$PACKAGE.BlueprintTransferHandler" -> {
                val method = owner.getMethodsByName("getRecipeType").single()
                val type = method.type.asClassOrInterfaceType()
                require(type.nameAsString == "RecipeType" && method.body.orElseThrow().statements.single().toString() == "return RecipeTypes.CRAFTING;")
                val imported = unit.imports.single { it.nameAsString == "mezz.jei.api.recipe.RecipeType" }
                actions += {
                    imported.setName("mezz.jei.api.recipe.types.IRecipeType")
                    type.setName("IRecipeType")
                }
            }
            "$PACKAGE.StockKeeperTransferHandler" -> actions += universalTransfer(unit, owner)
            "$PACKAGE.PotionFluidSubtypeInterpreter" -> actions += subtype(unit, owner)
        }
        return actions
    }

    private fun isCategoryDraw(method: MethodDeclaration) =
        method.nameAsString == "draw" && method.type.isVoidType && method.parameters.size == 5 &&
            method.getParameter(1).typeAsString == "IRecipeSlotsView" &&
            method.getParameter(2).typeAsString in setOf("GuiGraphics", "GuiGraphicsExtractor") &&
            method.parameters.drop(3).all { it.typeAsString == "double" }

    private fun categoryBounds(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val old = owner.getMethodsByName("getBackground").single()
        require(old.parameters.isEmpty() && old.typeAsString == "IDrawable" &&
            old.body.orElseThrow().statements.single().toString() == "return background;")
        return {
            removeOverride(old)
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public int getWidth() { return getBackground().getWidth(); }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public int getHeight() { return getBackground().getHeight(); }
            """.trimIndent()))
            // 1.21.1 JEI drew the background before category contents, followed by the slots.
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public void draw(T recipe, mezz.jei.api.gui.ingredient.IRecipeSlotsView slots,
                        net.minecraft.client.gui.GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
                    getBackground().draw(graphics, 0, 0);
                    $DRAW_CONTENTS(recipe, slots, graphics, mouseX, mouseY);
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                protected void $DRAW_CONTENTS(T recipe, mezz.jei.api.gui.ingredient.IRecipeSlotsView slots,
                        net.minecraft.client.gui.GuiGraphicsExtractor graphics, double mouseX, double mouseY) {}
            """.trimIndent()))
        }
    }

    private fun assemblyTooltip(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val old = owner.getMethodsByName("getTooltipStrings").single()
        require(old.parameters.map { it.typeAsString } == listOf("SequencedAssemblyRecipe", "IRecipeSlotsView", "double", "double"))
        return {
            removeOverride(old)
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public void getTooltip(mezz.jei.api.gui.builder.ITooltipBuilder tooltip, SequencedAssemblyRecipe recipe,
                        IRecipeSlotsView slots, double mouseX, double mouseY) {
                    tooltip.addAll(getTooltipStrings(recipe, slots, mouseX, mouseY));
                }
            """.trimIndent()))
        }
    }

    private fun universalTransfer(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val old = owner.getMethodsByName("getRecipeType").single()
        val contract = owner.implementedTypes.single { it.nameAsString == "IRecipeTransferHandler" }
        val types = contract.typeArguments.orElseThrow()
        require(types.map { it.asString() } == listOf("StockKeeperRequestMenu", "Object") &&
            old.parameters.isEmpty() && old.body.orElseThrow().statements.single().toString() == "return null;")
        val imported = unit.imports.single { it.nameAsString == "mezz.jei.api.recipe.transfer.IRecipeTransferHandler" }
        val oldType = unit.imports.single { it.nameAsString == "mezz.jei.api.recipe.RecipeType" }
        return {
            imported.setName("mezz.jei.api.recipe.transfer.IUniversalRecipeTransferHandler")
            contract.setName("IUniversalRecipeTransferHandler").setTypeArguments(NodeList(types.first().clone()))
            check(old.remove())
            check(oldType.remove())
        }
    }

    private fun subtype(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val contract = owner.implementedTypes.single { it.nameAsString == "IIngredientSubtypeInterpreter" }
        val method = owner.getMethodsByName("apply").single()
        require(method.parameters.map { it.typeAsString } == listOf("FluidStack", "UidContext") && method.typeAsString == "String")
        val empty = method.findAll(ReturnStmt::class.java).single {
            it.expression.orElse(null)?.toString() == "IIngredientSubtypeInterpreter.NONE"
        }
        val imported = unit.imports.single { it.nameAsString == "mezz.jei.api.ingredients.subtypes.IIngredientSubtypeInterpreter" }
        return {
            imported.setName("mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter")
            contract.setName("ISubtypeInterpreter")
            method.setName("getSubtypeData")
            // JEI 19.21.2 LegacyInterpreterAdapter converted the empty string sentinel to null.
            empty.setExpression(NullLiteralExpr())
        }
    }

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
    }

    private companion object {
        const val PACKAGE = "com.simibubi.create.compat.jei"
        const val DRAW_CONTENTS = "drawRecipeContents"
    }
}
