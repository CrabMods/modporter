package com.modporter.rules.backport

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr

/** Native built-in cooking methods only. Generic/custom cookers and smithing are not lowered. */
internal object Forge1192CategorizedCookingRule {
    private val methods=setOf("smelting","blasting","smoking","campfireCooking")
    private val values=setOf("BUILDING_BLOCKS","DECORATIONS","REDSTONE","TRANSPORTATION","TOOLS","COMBAT","FOOD","BREWING","MISC")
    private const val pkg="net.minecraft.data.recipes"
    private const val cooking="org.modporter.runtime.forge1192.data.CategorizedCooking"
    private const val category="org.modporter.runtime.forge1192.data.CategorizedCrafting"
    private val names=setOf("SimpleCookingRecipeBuilder","RecipeCategory","CategorizedCooking","CategorizedCrafting")
    data class Result(val java:String,val count:Int)

    /**
     * Modern smelting/blasting derive the book category from an open ItemLike before
     * construction, then the constructor reads it again. The deployed legacy helpers
     * construct once and inspect the resulting Item. Lexical ownership of the builder
     * says nothing about the result callback/identity, so this entry cannot lower it.
     */
    internal fun requireOutputCallbackParity(method: String) {
        require(method != "smelting" && method != "blasting") {
            "Categorized cooking HOLD for ${method}: original ItemLike.asItem() observation count/order is not proven by this input profile."
        }
    }

    fun rewrite(src:String, provenWildcardPackages:Set<String>):Result? {
        val ast=runCatching { StaticJavaParser.parse(src) }.getOrNull()?:return null
        val decl=ast.packageDeclaration.orElse(null)?:return null
        val allTypes=ast.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString } +
            ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).map { it.nameAsString }
        if(allTypes.any { it in names }) return null
        val wild=ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()
        fun simple(name:String) = ast.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier==name }
        fun owned(name:String):Boolean {
            val exact=simple(name)
            if(exact.isNotEmpty()) return exact.singleOrNull()?.nameAsString=="$pkg.$name"
            return pkg in wild && provenWildcardPackages.containsAll(wild)
        }
        if(!owned("SimpleCookingRecipeBuilder")||!owned("RecipeCategory")) return null
        for((s,fqn) in listOf("CategorizedCooking" to cooking,"CategorizedCrafting" to category)){
            val im=simple(s)
            if(im.isNotEmpty()&&im.singleOrNull()?.nameAsString!=fqn) return null
        }
        val edits=mutableListOf<Pair<Node,String>>()
        var n=0
        for(c in ast.findAll(MethodCallExpr::class.java)){
            val v=c.scope.orElse(null) as? NameExpr ?: continue
            if(v.nameAsString!="SimpleCookingRecipeBuilder"||c.nameAsString !in methods)continue
            val keyed=c.arguments.getOrNull(1)?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr()?:continue
            if(keyed.scope.toString()!="RecipeCategory")continue
            if(c.arguments.size!=5||c.typeArguments.isPresent||keyed.nameAsString !in values)return null
            requireOutputCallbackParity(c.nameAsString)
            edits+=v to "CategorizedCooking"
            edits+=keyed.scope to "CategorizedCrafting.Category"
            n++
        }
        if(n==0)return null
        val lines=listOf(0)+src.indices.filter {src[it]=='\n'}.map {it+1}
        fun span(x:Node):Pair<Int,Int> {
            val r=x.range.orElseThrow()
            return (lines[r.begin.line-1]+r.begin.column-1) to (lines[r.end.line-1]+r.end.column)
        }
        val plan=edits.map{(x,t)->val (a,b)=span(x);Triple(a,b,t)}.toMutableList()
        val add=listOf("CategorizedCooking" to cooking,"CategorizedCrafting" to category)
            .filter { simple(it.first).isEmpty() }.joinToString("") { "\nimport "+it.second+";" }
        if(add.isNotEmpty()) {
            val e=span(decl).second
            plan+=Triple(e,e,"\n"+add)
        }
        val explicit=simple("RecipeCategory").singleOrNull()
        if(explicit!=null&&ast.findAll(NameExpr::class.java).count { it.nameAsString=="RecipeCategory" }==n &&
            ast.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString=="RecipeCategory" }) {
            val (a,b)=span(explicit);plan+=Triple(a,b,"")
        }
        val sorted=plan.sortedByDescending{it.first}
        if(sorted.zipWithNext().any{(a,b)->b.second>a.first})return null
        var next=src
        for((a,b,t) in sorted)next=next.replaceRange(a,b,t)
        if(!runCatching {StaticJavaParser.parse(next)}.isSuccess)return null
        return Result(next,n)
    }
}
