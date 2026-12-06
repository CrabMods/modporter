package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt

/** Recipe reload runs before the item components that the first repair ingredient will use are bound. */
internal object Neo2612AetherRepairTemplates {
    private const val COOKING = "com.aetherteam.aether.recipe.recipes.item.AbstractAetherCookingRecipe"
    private const val REPAIR = "com.aetherteam.aether.recipe.recipes.item.AltarRepairRecipe"
    private const val TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when (type.fullyQualifiedName.orElse(null)) {
            COOKING -> listOf(planCookingConstructor(type))
            REPAIR -> listOf(planRepairConstructor(type))
            else -> emptyList()
        }
    }

    private fun superCall(constructor: ConstructorDeclaration): ExplicitConstructorInvocationStmt =
        (constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt)?.takeUnless { it.isThis }
            ?: throw IllegalArgumentException("Aether recipe constructor must call its proven superclass: $constructor")

    private fun planCookingConstructor(type: ClassOrInterfaceDeclaration): () -> Unit {
        val stack = type.constructors.singleOrNull {
            it.parameters.size == 7 && it.getParameter(4).typeAsString.substringAfterLast('.') == "ItemStack"
        } ?: throw IllegalArgumentException("Aether cooking recipe needs its legacy ItemStack constructor")
        val result = stack.getParameter(4)
        val invoke = superCall(stack)
        require(invoke.arguments.size == 7 && (invoke.getArgument(4) as? NameExpr)?.nameAsString == result.nameAsString &&
            stack.body.findAll(NameExpr::class.java).count { it.nameAsString == result.nameAsString } == 1) {
            "Aether cooking recipe result is used outside the vanilla superclass constructor"
        }

        return {
            require(invoke.arguments.size == 6) { "Aether cooking constructor was not migrated to the native template ABI" }
            val conversion = invoke.getArgument(3) as? MethodCallExpr
            require(conversion != null && conversion.nameAsString == "templateFromStack" &&
                (conversion.arguments.singleOrNull() as? NameExpr)?.nameAsString == result.nameAsString) {
                "Aether cooking constructor lacks its native result conversion"
            }
            val template = stack.clone()
            template.removeComment()
            template.setModifiers(Modifier.Keyword.PROTECTED)
            template.getParameter(4).setType(TEMPLATE)
            superCall(template).setArgument(3, NameExpr(result.nameAsString))

            // The original Stack-facing constructor remains an entry point for ordinary cooking recipes.
            val forwarding = ExplicitConstructorInvocationStmt().setThis(true)
            for (parameter in stack.parameters) {
                forwarding.addArgument(if (parameter === result) conversion.clone() else NameExpr(parameter.nameAsString))
            }
            stack.setBody(BlockStmt().addStatement(forwarding))
            type.addMember(template)
        }
    }

    private fun planRepairConstructor(type: ClassOrInterfaceDeclaration): () -> Unit {
        val constructor = type.constructors.singleOrNull()
            ?: throw IllegalArgumentException("Aether altar repair needs its single source constructor")
        val ingredient = constructor.getParameter(2)
        val invoke = superCall(constructor)
        val result = invoke.arguments.getOrNull(4) as? ArrayAccessExpr
        val items = result?.name as? MethodCallExpr
        require(invoke.arguments.size == 7 && result?.index?.toString() == "0" &&
            items?.nameAsString == "getItems" && items.arguments.isEmpty() &&
            (items.scope.orElse(null) as? NameExpr)?.nameAsString == ingredient.nameAsString) {
            "Aether altar repair result is not the first stack of its source ingredient"
        }
        return {
            // The legacy stack list enumerates the ingredient's holders in order with count 1.
            // A template keeps that first holder without consulting its world-bound components.
            invoke.setArgument(4, StaticJavaParser.parseExpression(
                "new $TEMPLATE(${ingredient.nameAsString}.items().findFirst().orElseThrow())"
            ))
        }
    }
}
