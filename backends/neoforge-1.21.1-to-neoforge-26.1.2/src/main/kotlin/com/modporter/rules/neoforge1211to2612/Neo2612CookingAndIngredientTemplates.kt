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
import com.github.javaparser.resolution.TypeSolver

/** Recipe reload runs before the item components that a first ingredient stack will use are bound. */
internal object Neo2612CookingAndIngredientTemplates {
    private const val ABSTRACT_COOKING = "net.minecraft.world.item.crafting.AbstractCookingRecipe"
    private const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"

    fun plan(unit: CompilationUnit, types: TypeSolver? = null): List<() -> Unit> {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val resolved = runCatching { type.resolve() }.getOrNull() ?: return emptyList()
        if (resolved.allAncestors.none { it.qualifiedName == ABSTRACT_COOKING }) return emptyList()

        val actions = mutableListOf<() -> Unit>()
        if (type.isAbstract && resolved.ancestors.any { it.qualifiedName == ABSTRACT_COOKING }) {
            planCookingConstructor(type)?.let { actions += it }
        }
        actions += planRepairConstructors(type, types)
        return actions
    }

    private fun superCall(constructor: ConstructorDeclaration): ExplicitConstructorInvocationStmt? =
        (constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt)?.takeUnless { it.isThis }

    private fun planCookingConstructor(type: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val stack = type.constructors.singleOrNull { ctor ->
            if (ctor.parameters.size != 7 || ctor.getParameter(4).typeAsString.substringAfterLast('.') != "ItemStack") {
                return@singleOrNull false
            }
            val invoke = superCall(ctor) ?: return@singleOrNull false
            val result = ctor.getParameter(4)
            invoke.arguments.size == 7 &&
                (invoke.getArgument(4) as? NameExpr)?.nameAsString == result.nameAsString &&
                ctor.body.findAll(NameExpr::class.java).count { it.nameAsString == result.nameAsString } == 1
        } ?: return null

        val result = stack.getParameter(4)
        val invoke = superCall(stack)!!

        return {
            require(invoke.arguments.size == 6) {
                "Abstract cooking recipe constructor was not migrated to the native template ABI: ${type.nameAsString}"
            }
            val conversion = invoke.getArgument(3) as? MethodCallExpr
            require(conversion != null && conversion.nameAsString == "templateFromStack" &&
                (conversion.arguments.singleOrNull() as? NameExpr)?.nameAsString == result.nameAsString) {
                "Abstract cooking recipe constructor lacks its native result conversion: ${type.nameAsString}"
            }
            val template = stack.clone()
            template.removeComment()
            template.setModifiers(Modifier.Keyword.PROTECTED)
            template.getParameter(4).setType(TEMPLATE)
            superCall(template)!!.setArgument(3, NameExpr(result.nameAsString))

            // The original Stack-facing constructor remains an entry point for ordinary cooking recipes.
            val forwarding = ExplicitConstructorInvocationStmt().setThis(true)
            for (parameter in stack.parameters) {
                forwarding.addArgument(if (parameter === result) conversion.clone() else NameExpr(parameter.nameAsString))
            }
            stack.setBody(BlockStmt().addStatement(forwarding))
            type.addMember(template)
        }
    }

    /** Detects `super(..., ingredient.getItems()[0], ...)` inside any cooking recipe constructor. */
    fun isDeferredRepairStackCall(call: MethodCallExpr, types: TypeSolver? = null): Boolean {
        if (call.nameAsString != "getItems" || call.arguments.isNotEmpty()) return false
        val access = call.parentNode.orElse(null) as? ArrayAccessExpr ?: return false
        if (access.name !== call || access.index.toString() != "0") return false
        val invoke = access.parentNode.orElse(null) as? ExplicitConstructorInvocationStmt ?: return false
        if (invoke.isThis || invoke.arguments.size != 7 || invoke.getArgument(4) !== access) return false
        val ctor = invoke.findAncestor(ConstructorDeclaration::class.java).orElse(null) ?: return false
        val owner = ctor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val resolved = runCatching { owner.resolve() }.getOrNull() ?: return false
        if (resolved.allAncestors.none { it.qualifiedName == ABSTRACT_COOKING }) return false
        val scope = call.scope.orElse(null) ?: return false
        val scopeType = types?.let { runCatching { Neo2612Resolution.type(scope, it).describe() }.getOrNull() }
            ?: runCatching { scope.calculateResolvedType().describe() }.getOrNull()
        return scopeType == INGREDIENT
    }

    private fun planRepairConstructors(type: ClassOrInterfaceDeclaration, types: TypeSolver?): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (constructor in type.constructors) {
            val invoke = superCall(constructor) ?: continue
            if (invoke.arguments.size != 7) continue
            val result = invoke.getArgument(4) as? ArrayAccessExpr ?: continue
            val items = result.name as? MethodCallExpr ?: continue
            if (result.index.toString() != "0" || items.nameAsString != "getItems" || items.arguments.isNotEmpty()) continue
            val scope = items.scope.orElse(null) ?: continue
            val scopeType = types?.let { runCatching { Neo2612Resolution.type(scope, it).describe() }.getOrNull() }
                ?: runCatching { scope.calculateResolvedType().describe() }.getOrNull()
            if (scopeType != INGREDIENT) continue
            val ingredientExpr = scope.clone()
            actions += {
                // The legacy stack list enumerates the ingredient's holders in order with count 1.
                // A template keeps that first holder without consulting its world-bound components.
                val targetIndex = if (invoke.arguments.size == 6) 3 else 4
                invoke.setArgument(targetIndex, StaticJavaParser.parseExpression(
                    "new $TEMPLATE($ingredientExpr.items().findFirst().orElseThrow())"
                ))
            }
        }
        return actions
    }
}
