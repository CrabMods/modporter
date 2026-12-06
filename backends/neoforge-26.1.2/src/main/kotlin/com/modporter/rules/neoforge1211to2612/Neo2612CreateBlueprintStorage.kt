package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr

/** The pinned blueprint persists one journaled inventory per recipe section. */
internal object Neo2612CreateBlueprintStorage {
    private const val SECTION = "com.simibubi.create.content.equipment.blueprint.BlueprintEntity.BlueprintSection"

    fun readsSection(read: Node, compound: Expression): Boolean {
        val call = read as? MethodCallExpr ?: return false
        return call.nameAsString == "deserializeNBT" && call.scope.orElse(null).toString() == "newInv" &&
            (compound as? NameExpr)?.nameAsString == "invNBT" && sectionMethod(call, "getItems")
    }

    fun writesSection(call: MethodCallExpr): Boolean {
        val put = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return call.nameAsString == "serializeNBT" && call.scope.orElse(null).toString() == "inventory" &&
            put.nameAsString == "put" && put.arguments.size == 2 && put.getArgument(0).toString() == "index + \"\"" &&
            put.getArgument(1) === call && sectionMethod(call, "save")
    }

    /** The audited ListFilterItem factory returns its own newly allocated, journaled handler. */
    fun writesFilter(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "serializeNBT" || call.scope.orElse(null).toString() != "filterItems") return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return method.nameAsString == "convertIngredientToFilter" &&
            owner.fullyQualifiedName.orElse(null) == Neo2612CreateBlueprintIngredients.OWNER
    }

    private fun sectionMethod(call: MethodCallExpr, name: String): Boolean {
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return method.nameAsString == name && owner.fullyQualifiedName.orElse(null) == SECTION
    }
}
