package com.modporter.rules.backport

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr

/** Closed source binding for the modern shaped/shapeless factory form only. */
internal object Forge1192CategorizedCraftingRule {
    private const val base = "net.minecraft.data.recipes"
    private const val runtime = "org.modporter.runtime.forge1192.data.CategorizedCrafting"
    private val factories = mapOf("ShapedRecipeBuilder" to "shaped", "ShapelessRecipeBuilder" to "shapeless")
    private val categories = setOf("BUILDING_BLOCKS","DECORATIONS","REDSTONE","TRANSPORTATION","TOOLS","COMBAT","FOOD","BREWING","MISC")
    data class Result(val java: String, val shaped: Int, val shapeless: Int)

    fun rewrite(src: String, provenUniqueNativeWildcardImports: Set<String>): Result? {
        val ast = runCatching { StaticJavaParser.parse(src) }.getOrNull() ?: return null
        val pkg = ast.packageDeclaration.orElse(null) ?: return null
        val names = factories.keys + setOf("RecipeCategory","CategorizedCrafting")
        val shadow = ast.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).map { it.nameAsString }
        if (shadow.any { it in names }) return null
        val wi = ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()
        fun owner(simple: String): Boolean {
            val direct = ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
            if (direct.isNotEmpty()) return direct.singleOrNull()?.nameAsString == "$base.$simple"
            return base in wi && provenUniqueNativeWildcardImports.containsAll(wi)
        }
        val runtimeImport = ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == "CategorizedCrafting" }
        if (runtimeImport.isNotEmpty() && runtimeImport.singleOrNull()?.nameAsString != runtime) return null
        if ((setOf("CategorizedCrafting") intersect ast.imports.filter { it.isStatic && !it.isAsterisk }.map { it.name.identifier }.toSet()).isNotEmpty()) return null
        val calls = ast.findAll(MethodCallExpr::class.java)
        val edits = mutableListOf<Pair<Node,String>>()
        var shaped=0
        var shapeless=0
        for (call in calls) {
            val scope = call.scope.orElse(null) as? NameExpr ?: continue
            if (factories[scope.nameAsString] != call.nameAsString || !owner(scope.nameAsString)) continue
            val category = call.arguments.firstOrNull()?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr() ?: continue
            if (category.scope.toString() != "RecipeCategory") continue
            if (category.nameAsString !in categories || !owner("RecipeCategory") || call.arguments.size !in 2..3 || call.typeArguments.isPresent) return null
            edits += scope to "CategorizedCrafting"
            edits += category.scope to "CategorizedCrafting.Category"
            if (call.nameAsString == "shaped") shaped++ else shapeless++
        }
        if (edits.isEmpty()) return null
        // Old behavior for explicit modern notification settings needs a separately gated adapter.
        if (calls.any { it.nameAsString == "showNotification" }) return null
        val lines = listOf(0) + src.indices.filter { src[it]=='\n' }.map { it+1 }
        fun span(n: Node): Pair<Int,Int> {
            val r=n.range.orElseThrow()
            return (lines[r.begin.line-1]+r.begin.column-1) to (lines[r.end.line-1]+r.end.column)
        }
        val plan=edits.map { (n,t)->val (s,e)=span(n);Triple(s,e,t) }.toMutableList()
        if (runtimeImport.isEmpty()) {
            val end=span(pkg).second
            plan+=Triple(end,end,"\n\nimport " + runtime + ";")
        }
        // If ordinary/custom category uses remain, leave their import live for the next rule.
        val explicitCat=ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString=="$base.RecipeCategory" }
        if (explicitCat!=null && ast.findAll(NameExpr::class.java).count { it.nameAsString=="RecipeCategory" } == shaped+shapeless &&
            ast.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString=="RecipeCategory" }) {
            val (s,e)=span(explicitCat); plan+=Triple(s,e,"")
        }
        val sorted=plan.sortedByDescending { it.first }
        if (sorted.zipWithNext().any { (a,b)-> b.second>a.first }) return null
        var result=src
        for ((s,e,t) in sorted) result=result.replaceRange(s,e,t)
        if (!runCatching { StaticJavaParser.parse(result) }.isSuccess) return null
        return Result(result,shaped,shapeless)
    }
}
