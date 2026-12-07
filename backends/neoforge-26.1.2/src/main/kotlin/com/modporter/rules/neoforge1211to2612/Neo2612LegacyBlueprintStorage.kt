package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** Recognizes blueprint-section storage and ingredient-to-filter handler serialization by AST shape. */
internal object Neo2612LegacyBlueprintStorage {
    private const val HANDLER = "net.neoforged.neoforge.items.ItemStackHandler"
    private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
    private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
    private const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"

    fun readsSection(read: Node, compound: Expression): Boolean {
        val call = read as? MethodCallExpr ?: return false
        if (call.nameAsString != "deserializeNBT" || call.arguments.size != 2) return false
        val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val compoundName = (compound as? NameExpr)?.nameAsString ?: return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!isSectionClass(owner) || method.parameters.size != 1) return false
        if (runCatching { method.getParameter(0).type.resolve().describe() == PROVIDER }.getOrDefault(false).not()) return false
        if (runCatching { method.type.resolve().describe() == HANDLER }.getOrDefault(false).not()) return false
        val localInv = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == scopeName } ?: return false
        val init = localInv.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        if (runCatching { init.type.resolve().describe() == HANDLER }.getOrDefault(false).not()) return false
        val compoundVar = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == compoundName } ?: return false
        val getCompound = compoundVar.initializer.orElse(null) as? MethodCallExpr ?: return false
        return getCompound.nameAsString == "getCompound" && getCompound.arguments.singleOrNull()?.toString() == "index + \"\""
    }

    fun writesSection(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "serializeNBT" || call.arguments.size != 1) return false
        val put = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (put.nameAsString != "put" || put.arguments.size != 2 || put.getArgument(0).toString() != "index + \"\"" ||
            put.getArgument(1) !== call) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!isSectionClass(owner) || !method.type.isVoidType || method.parameters.size != 2) return false
        return runCatching {
            method.getParameter(0).type.resolve().describe() == HANDLER &&
                method.getParameter(1).type.resolve().describe() == PROVIDER
        }.getOrDefault(false) && (call.scope.orElse(null) as? NameExpr)?.nameAsString == method.getParameter(0).nameAsString
    }

    /** Matches a static ingredient-to-filter converter allocating its own handler and storing its serialized Items tag. */
    fun writesFilter(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "serializeNBT" || call.arguments.size != 1) return false
        val put = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (put.nameAsString != "put" || put.arguments.size != 2 ||
            put.getArgument(0).toString() != "\"Items\"" || put.getArgument(1) !== call) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!method.isStatic || method.parameters.size != 2) return false
        val hasShape = runCatching {
            method.type.resolve().describe() == ITEM_STACK &&
                method.getParameter(0).type.resolve().describe() == INGREDIENT &&
                method.getParameter(1).type.resolve().describe() == PROVIDER
        }.getOrDefault(false)
        if (!hasShape) return false
        val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == scopeName } ?: return false
        val factory = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        return factory.nameAsString == "getFilterItemHandler" &&
            runCatching { local.type.resolve().describe() == HANDLER }.getOrDefault(false)
    }

    private fun isSectionClass(owner: ClassOrInterfaceDeclaration): Boolean {
        val outer = owner.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val hasIndex = owner.getFieldByName("index").map { !it.isStatic && it.getVariable(0).type.asString() == "int" }.orElse(false)
        if (!hasIndex) return false
        val hasRecipeCompound = outer.methods.any { m ->
            m.parameters.isEmpty() && runCatching { m.type.resolve().describe() == COMPOUND }.getOrDefault(false) &&
                m.body.map { b ->
                    b.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getPersistentData" } &&
                        b.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java).any { it.value == "Recipes" }
                }.orElse(false)
        }
        if (!hasRecipeCompound) return false
        val hasSave = owner.methods.any { m ->
            m.type.isVoidType && m.parameters.size == 2 &&
                runCatching { m.getParameter(0).type.resolve().describe() == HANDLER && m.getParameter(1).type.resolve().describe() == PROVIDER }.getOrDefault(false) &&
                m.findAll(MethodCallExpr::class.java).any { it.nameAsString == "serializeNBT" }
        }
        val hasRead = owner.methods.any { m ->
            m.parameters.size == 1 &&
                runCatching { m.type.resolve().describe() == HANDLER && m.getParameter(0).type.resolve().describe() == PROVIDER }.getOrDefault(false) &&
                m.findAll(MethodCallExpr::class.java).any { it.nameAsString == "deserializeNBT" }
        }
        return hasSave && hasRead
    }
}
