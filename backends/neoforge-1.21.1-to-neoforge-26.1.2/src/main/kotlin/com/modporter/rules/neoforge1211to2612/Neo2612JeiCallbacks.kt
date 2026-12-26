package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration

/** Move JEI category, transfer, and subtype callbacks onto the pinned 26.1.2 JEI API. */
internal class Neo2612JeiCallbacks(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        if (unit.imports.none { it.nameAsString.startsWith("mezz.jei.api.") }) return emptyList()
        val actions = mutableListOf<() -> Unit>()

        if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == RECIPE_INGREDIENT_ROLE }) {
            for (catalyst in unit.findAll(FieldAccessExpr::class.java).filter {
                it.nameAsString == "CATALYST" && it.scope.toString() == "RecipeIngredientRole"
            }) {
                actions += { catalyst.setName("CRAFTING_STATION") }
            }
        }

        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return actions
        val isCategory = owner.implementedTypes.any { it.nameAsString == "IRecipeCategory" } ||
            runCatching { owner.resolve().allAncestors.any { it.qualifiedName == RECIPE_CATEGORY } }.getOrDefault(false)
        if (isCategory) {
            if (declaresLegacyBackground(owner) && owner.getMethodsByName("getWidth").isEmpty()) {
                actions += categoryBounds(owner)
            } else {
                if (declaresLegacyBackground(owner)) {
                    for (bg in owner.getMethodsByName("getBackground").filter { !it.isStatic && it.parameters.isEmpty() }) {
                        if (bg.annotations.any { it.nameAsString in setOf("Override", "java.lang.Override") }) {
                            actions += { bg.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                        }
                    }
                }
                if (inheritsLegacyBackground(owner)) {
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
            }
            val legacyTooltip = owner.getMethodsByName("getTooltipStrings").singleOrNull {
                it.parameters.size == 4 &&
                    it.getParameter(1).typeAsString == "IRecipeSlotsView" &&
                    it.getParameter(2).typeAsString == "double" &&
                    it.getParameter(3).typeAsString == "double"
            }
            if (legacyTooltip != null && owner.getMethodsByName("getTooltip").isEmpty()) {
                actions += categoryTooltip(owner, legacyTooltip)
            }
        }

        if (owner.implementedTypes.any { it.nameAsString == "IRecipeTransferHandler" } &&
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TRANSFER_HANDLER }) {
            val getRecipeType = owner.getMethodsByName("getRecipeType").singleOrNull()
            val contract = owner.implementedTypes.single { it.nameAsString == "IRecipeTransferHandler" }
            val typeArgs = contract.typeArguments.orElse(null)
            if (getRecipeType != null && getRecipeType.parameters.isEmpty() && typeArgs != null && typeArgs.size == 2) {
                val returnsNull = getRecipeType.body.orElse(null)?.statements?.singleOrNull()?.toString() == "return null;"
                if (typeArgs[1].asString() == "Object" && returnsNull) {
                    actions += universalTransfer(unit, owner, getRecipeType, contract, typeArgs.first().clone())
                } else if (getRecipeType.type.asString().substringBefore('<') == "RecipeType") {
                    val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == LEGACY_RECIPE_TYPE }
                    if (imported != null) {
                        val type = getRecipeType.type.asClassOrInterfaceType()
                        actions += {
                            imported.setName(TARGET_RECIPE_TYPE)
                            type.setName("IRecipeType")
                        }
                    }
                }
            }
        }

        if (owner.implementedTypes.any { it.nameAsString == "IIngredientSubtypeInterpreter" } &&
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == LEGACY_SUBTYPE }) {
            subtype(unit, owner)?.let { actions += it }
        }

        return actions
    }

    private fun declaresLegacyBackground(decl: ClassOrInterfaceDeclaration): Boolean =
        decl.getMethodsByName("getBackground").any {
            it.parameters.isEmpty() && it.typeAsString == "IDrawable" && it.body.isPresent
        }

    private fun inheritsLegacyBackground(decl: ClassOrInterfaceDeclaration): Boolean =
        runCatching {
            decl.resolve().allAncestors.any { ancestor ->
                val projectClass = ancestor.typeDeclaration.orElse(null) as? JavaParserClassDeclaration
                projectClass != null && declaresLegacyBackground(projectClass.wrappedNode) &&
                    projectClass.wrappedNode.getMethodsByName("getWidth").isEmpty()
            }
        }.getOrDefault(false)

    private fun isCategoryDraw(method: MethodDeclaration) =
        method.nameAsString == "draw" && method.type.isVoidType && method.parameters.size == 5 &&
            method.getParameter(1).typeAsString == "IRecipeSlotsView" &&
            method.getParameter(2).typeAsString in setOf("GuiGraphics", "GuiGraphicsExtractor") &&
            method.parameters.drop(3).all { it.typeAsString == "double" }

    private fun categoryBounds(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val old = owner.getMethodsByName("getBackground").single { it.parameters.isEmpty() && it.typeAsString == "IDrawable" }
        val recipeTypeParam = owner.implementedTypes.firstOrNull { it.nameAsString == "IRecipeCategory" }
            ?.typeArguments?.orElse(null)?.firstOrNull()?.asString()
            ?: owner.typeParameters.firstOrNull()?.nameAsString ?: "Object"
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
                public void draw($recipeTypeParam recipe, mezz.jei.api.gui.ingredient.IRecipeSlotsView slots,
                        net.minecraft.client.gui.GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
                    getBackground().draw(graphics, 0, 0);
                    $DRAW_CONTENTS(recipe, slots, graphics, mouseX, mouseY);
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                protected void $DRAW_CONTENTS($recipeTypeParam recipe, mezz.jei.api.gui.ingredient.IRecipeSlotsView slots,
                        net.minecraft.client.gui.GuiGraphicsExtractor graphics, double mouseX, double mouseY) {}
            """.trimIndent()))
        }
    }

    private fun categoryTooltip(owner: ClassOrInterfaceDeclaration, old: MethodDeclaration): () -> Unit {
        val recipeType = old.getParameter(0).typeAsString
        return {
            removeOverride(old)
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public void getTooltip(mezz.jei.api.gui.builder.ITooltipBuilder tooltip, $recipeType recipe,
                        IRecipeSlotsView slots, double mouseX, double mouseY) {
                    tooltip.addAll(getTooltipStrings(recipe, slots, mouseX, mouseY));
                }
            """.trimIndent()))
        }
    }

    private fun universalTransfer(
        unit: CompilationUnit,
        owner: ClassOrInterfaceDeclaration,
        old: MethodDeclaration,
        contract: ClassOrInterfaceType,
        containerType: com.github.javaparser.ast.type.Type
    ): () -> Unit {
        val imported = unit.imports.single { it.nameAsString == TRANSFER_HANDLER }
        val oldType = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == LEGACY_RECIPE_TYPE }
        return {
            imported.setName("mezz.jei.api.recipe.transfer.IUniversalRecipeTransferHandler")
            contract.setName("IUniversalRecipeTransferHandler").setTypeArguments(NodeList(containerType))
            check(old.remove())
            if (oldType != null &&
                unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RecipeType" } &&
                unit.findAll(NameExpr::class.java).none { it.nameAsString == "RecipeType" }) {
                oldType.remove()
            }
        }
    }

    private fun subtype(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val contract = owner.implementedTypes.single { it.nameAsString == "IIngredientSubtypeInterpreter" }
        val method = owner.getMethodsByName("apply").singleOrNull {
            it.parameters.size == 2 && it.getParameter(1).typeAsString == "UidContext" && it.typeAsString == "String"
        } ?: return null
        val emptyReturns = method.findAll(ReturnStmt::class.java).filter {
            it.expression.orElse(null)?.toString() == "IIngredientSubtypeInterpreter.NONE"
        }
        val imported = unit.imports.single { it.nameAsString == LEGACY_SUBTYPE }
        return {
            imported.setName("mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter")
            contract.setName("ISubtypeInterpreter")
            method.setName("getSubtypeData")
            // JEI 19.21.2 LegacyInterpreterAdapter converted the empty string sentinel to null.
            emptyReturns.forEach { it.setExpression(NullLiteralExpr()) }
        }
    }

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
    }

    private companion object {
        const val RECIPE_CATEGORY = "mezz.jei.api.recipe.category.IRecipeCategory"
        const val RECIPE_INGREDIENT_ROLE = "mezz.jei.api.recipe.RecipeIngredientRole"
        const val TRANSFER_HANDLER = "mezz.jei.api.recipe.transfer.IRecipeTransferHandler"
        const val LEGACY_RECIPE_TYPE = "mezz.jei.api.recipe.RecipeType"
        const val TARGET_RECIPE_TYPE = "mezz.jei.api.recipe.types.IRecipeType"
        const val LEGACY_SUBTYPE = "mezz.jei.api.ingredients.subtypes.IIngredientSubtypeInterpreter"
        const val DRAW_CONTENTS = "drawRecipeContents"
    }
}
