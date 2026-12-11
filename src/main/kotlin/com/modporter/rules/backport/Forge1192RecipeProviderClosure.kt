package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

/** Draft closed-graph lowering. Only invoke after the pinned provider/source/native ABI evidence is established. */
internal object Forge1192RecipeProviderClosure {
    private const val recipes="net.minecraft.data.recipes"
    private const val oldCategory="org.modporter.runtime.forge1192.data.CategorizedCrafting.Category"
    private const val providerBuilders="org.modporter.runtime.forge1192.data.CategorizedRecipeProviderBuilders"
    private const val runtime="org.modporter.runtime.forge1192."
    private val categoryNames=setOf("BUILDING_BLOCKS","DECORATIONS","REDSTONE","TRANSPORTATION","TOOLS","COMBAT","FOOD","BREWING","MISC")
    private val factory=mapOf(
        "ShapedRecipeBuilder" to mapOf("shaped" to Triple(0,2..3,"data.CategorizedCrafting")),
        "ShapelessRecipeBuilder" to mapOf("shapeless" to Triple(0,2..3,"data.CategorizedCrafting")),
        "SimpleCookingRecipeBuilder" to setOf("smelting","blasting","smoking","campfireCooking").associateWith{Triple(1,5..5,"data.CategorizedCooking")},
        "SingleItemRecipeBuilder" to mapOf("stonecutting" to Triple(1,3..4,"data.CategorizedSingleItem")),
        "SmithingTransformRecipeBuilder" to mapOf("smithing" to Triple(3,5..5,"smithing.ThreeInputTransformBuilder"))
    )
    private val inherited=mapOf("buttonBuilder" to (2 to null),"doorBuilder" to (2 to null),"trapdoorBuilder" to (2 to null),
        "slabBuilder" to (3 to 0),"pressurePlateBuilder" to (3 to 0),"stairBuilder" to (2 to null),
        "planksFromLogs" to (4 to null),"slab" to (4 to 1),"wall" to (4 to 1),"twoByTwoPacker" to (4 to 1),"woodFromLogs" to (3 to null),"woodenBoat" to (3 to null))
    data class Evidence(val missingProvider: String, val generatedProvider: String, val providerClasses: Set<String>,
        val nativeInheritedMethods: Set<String>, val provenWildcardPackages: Set<String>, val runtimeIdentity: String,
        val nativeTemplateIdentityProved: Boolean)
    data class Result(val java:String, val edits:Int, val recognizedCalls:Int)
    fun rewrite(src:String, evidence:Evidence):Result? {
        if(!evidence.runtimeIdentity.matches(Regex("[0-9a-f]{64}")) || !evidence.generatedProvider.contains('.') || evidence.generatedProvider==evidence.missingProvider ||
            evidence.nativeInheritedMethods.any{it !in inherited})return null
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val cu=parser.parse(src).takeIf{it.isSuccessful}?.result?.orElse(null)?:return null
        val decl=cu.packageDeclaration.orElse(null)?:return null
        val primary=cu.types.singleOrNull() as? ClassOrInterfaceDeclaration?:return null
        val inProvider=decl.nameAsString+"."+primary.nameAsString in evidence.providerClasses
        val wild=cu.imports.filter{!it.isStatic && it.isAsterisk}.map{it.nameAsString}.toSet()
        val locals=cu.findAll(ClassOrInterfaceDeclaration::class.java).map{it.nameAsString}+
            cu.findAll(Parameter::class.java).map{it.nameAsString}+
            cu.findAll(VariableDeclarator::class.java).map{it.nameAsString}+
            cu.findAll(TypeParameter::class.java).map{it.nameAsString}
        val special=factory.keys+setOf("RecipeCategory","PackOutput","ContextAwarePredicate","Items")
        if(locals.any{it in special})return null
        fun imp(simple:String,fqn:String):Boolean {
            val matches=cu.imports.filter{!it.isStatic && !it.isAsterisk && it.name.identifier==simple}
            if(matches.isNotEmpty())return matches.singleOrNull()?.nameAsString==fqn
            return fqn.substringBeforeLast('.') in wild && evidence.provenWildcardPackages.containsAll(wild)
        }
        fun category(node:Node):Boolean {
            val field=node as? FieldAccessExpr?:return false
            return field.scope.toString()=="RecipeCategory" && field.nameAsString in categoryNames && imp("RecipeCategory",recipes+".RecipeCategory")
        }
        val edits=java.util.IdentityHashMap<Node,String>()
        val remove=mutableListOf<Node>()
        val explicitCategory=cu.imports.singleOrNull{!it.isStatic && !it.isAsterisk && it.nameAsString==recipes+".RecipeCategory"}
        if(explicitCategory!=null)remove+=explicitCategory
        var recognized=0
        for(c in cu.findAll(MethodCallExpr::class.java)){
            val simple=(c.scope.orElse(null) as? NameExpr)?.nameAsString
            val f=simple?.let{factory[it]?.get(c.nameAsString)}
            if(f!=null && imp(simple,recipes+"."+simple)){
                val (i,arity,target)=f
                if(c.arguments.size !in arity || c.typeArguments.isPresent || !category(c.arguments[i]))return null
                if(simple=="SimpleCookingRecipeBuilder")Forge1192CategorizedCookingRule.requireOutputCallbackParity(c.nameAsString)
                if(simple=="SmithingTransformRecipeBuilder"&&!evidence.nativeTemplateIdentityProved)return null
                edits[c.scope.get()]=runtime+target
                recognized++
            }
            val shape=inherited[c.nameAsString]
            if(shape!=null && !c.scope.isPresent && inProvider && c.nameAsString in evidence.nativeInheritedMethods) {
                val (arity,i)=shape
                if(c.arguments.size!=arity || (i!=null && !category(c.arguments[i])) || c.typeArguments.isPresent)return null
                if(cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).any{it.nameAsString==c.nameAsString}||
                    cu.imports.any{it.isStatic&&(it.isAsterisk||it.name.identifier==c.nameAsString)})return null
                edits[c.name]=providerBuilders+"."+c.nameAsString
                recognized++
            }
            if(c.nameAsString=="getFolderName" && c.arguments.isEmpty()){
                val field=c.scope.orElse(null) as? FieldAccessExpr?:continue
                if(field.scope.toString()!="this")continue
                val decls=primary.fields.flatMap{it.variables}.filter{it.nameAsString==field.nameAsString}
                if(decls.size==1 && decls.single().type.asString()=="RecipeCategory" && imp("RecipeCategory",recipes+".RecipeCategory"))
                    edits[c.name]="folder"
            }
        }
        for(t in cu.findAll(ClassOrInterfaceType::class.java)) when(t.nameAsString){
            "RecipeCategory"->if(!t.scope.isPresent && imp("RecipeCategory",recipes+".RecipeCategory"))edits[t]=oldCategory
            "PackOutput"->if(!t.scope.isPresent && inProvider && imp("PackOutput","net.minecraft.data.PackOutput")){
                val par=t.parentNode.orElse(null) as? Parameter ?:return null
                val cons=par.parentNode.orElse(null) as? com.github.javaparser.ast.body.ConstructorDeclaration?:return null
                if(cons.parentNode.orElse(null)!=primary || cons.body.statements.firstOrNull()?.toString()?.startsWith("super(" + par.nameAsString)!=true)return null
                edits[t]="net.minecraft.data.DataGenerator"
            }
        }
        for(f in cu.findAll(FieldAccessExpr::class.java)){
            if(category(f))edits[f.scope]=oldCategory
            if(f.toString()=="ContextAwarePredicate.ANY" && imp("ContextAwarePredicate","net.minecraft.advancements.critereon.ContextAwarePredicate")){
                val par=f.parentNode.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr?:return null
                if(par.type.asString()!="InventoryChangeTrigger.TriggerInstance" || par.arguments.firstOrNull()!=f ||
                    !imp("InventoryChangeTrigger","net.minecraft.advancements.critereon.InventoryChangeTrigger")) return null
                edits[f]="net.minecraft.advancements.critereon.EntityPredicate.Composite.ANY"
            }
            if(f.toString()=="Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE" && imp("Items","net.minecraft.world.item.Items")){
                if(!evidence.nativeTemplateIdentityProved)return null
                val ingredient=f.parentNode.orElse(null) as? MethodCallExpr?:return null
                val parent=ingredient.parentNode.orElse(null) as? MethodCallExpr?:return null
                if(ingredient.nameAsString!="of" || ingredient.scope.orElse(null)?.toString()!="Ingredient" ||
                    parent.nameAsString!="smithing" || parent.arguments.firstOrNull()!=ingredient || parent.scope.orElse(null) !in edits)return null
                edits[f]=runtime+"smithing.SmithingTemplates.NETHERITE_UPGRADE_SMITHING_TEMPLATE.get()"
            }
        }
        if(inProvider && primary.extendedTypes.size==1 && imp(primary.extendedTypes.single().nameAsString,evidence.missingProvider)){
            val base=primary.extendedTypes.single()
            if(base.typeArguments.isPresent||base.scope.isPresent)return null
            edits[base]=evidence.generatedProvider
            remove+=cu.imports.filter{!it.isStatic && !it.isAsterisk && it.nameAsString==evidence.missingProvider}
        }
        for((s,fqn) in listOf("PackOutput" to "net.minecraft.data.PackOutput",
              "ContextAwarePredicate" to "net.minecraft.advancements.critereon.ContextAwarePredicate")){
            val live=cu.findAll(ClassOrInterfaceType::class.java).any{it.nameAsString==s&&it !in edits} ||
                cu.findAll(NameExpr::class.java).any{it.nameAsString==s && it !in edits && it.parentNode.orElse(null) !in edits}
            if(!live)remove+=cu.imports.filter{!it.isStatic&&!it.isAsterisk&&it.nameAsString==fqn}
        }
        if(edits.isEmpty())return null
        val lines=listOf(0)+src.indices.filter{src[it]=='\n'}.map{it+1}
        val plan=(edits.toList()+remove.map{it to ""}).map{(node,value)->
            val range=node.range.orElseThrow()
            Triple(lines[range.begin.line-1]+range.begin.column-1,lines[range.end.line-1]+range.end.column,value)
        }.sortedByDescending{it.first}
        if(plan.zipWithNext().any{(a,b)->b.second>a.first})return null
        var next=src
        for((a,b,v) in plan)next=next.replaceRange(a,b,v)
        if(!parser.parse(next).isSuccessful)return null
        return Result(next,edits.size,recognized)
    }
}
