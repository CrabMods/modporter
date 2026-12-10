package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Migrate only native Forge display recipe builder roles, not render method descriptors or external provider contracts. */
internal object Forge1192ModelDisplaySlots : Pass {
    override val name="Forge 1.19.2 typed model display slots"
    override val order=22
    private const val source="net.minecraft.world.item.ItemDisplayContext"
    private const val target="net.minecraft.client.renderer.block.model.ItemTransforms.TransformType"
    private const val provider="net.minecraftforge.client.model.generators.ItemModelProvider"
    private val modelTypes=setOf("net.minecraftforge.client.model.generators.ItemModelBuilder","net.minecraftforge.client.model.generators.ModelBuilder")
    private val slots=setOf("NONE","THIRD_PERSON_LEFT_HAND","THIRD_PERSON_RIGHT_HAND","FIRST_PERSON_LEFT_HAND","FIRST_PERSON_RIGHT_HAND",
        "HEAD","GUI","GROUND","FIXED")
    private enum class Role { MODEL, DISPLAY, VECTORS }
    private data class Edit(val from:Int,val to:Int,val after:String)

    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private fun imports(u:CompilationUnit,fqn:String)=u.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString==fqn }
    private fun roles(u:CompilationUnit, cls:ClassOrInterfaceDeclaration, method:MethodDeclaration, e:Expression):Role? {
        val nativeProvider=imports(u,provider).size==1 && cls.extendedTypes.singleOrNull()?.asString()=="ItemModelProvider" &&
             cls.getMethodsByName("withExistingParent").isEmpty()
        fun model(type:String):Boolean=modelTypes.any { type==it || type==it.substringAfterLast('.') && imports(u,it).size==1 }
        return when(e) {
            is EnclosedExpr -> roles(u,cls,method,e.inner)
            is NameExpr -> {
                val locals=method.findAll(VariableDeclarator::class.java).filter { it.nameAsString==e.nameAsString }
                val args=method.findAll(Parameter::class.java).filter { it.nameAsString==e.nameAsString }
                if(locals.isNotEmpty() || args.size!=1 || args.single().parentNode.orElse(null)!==method ||
                    args.single().isVarArgs || !model(args.single().type.asString())) null else Role.MODEL
            }
            is ObjectCreationExpr -> if(model(e.type.asString()) && !e.anonymousClassBody.isPresent) Role.MODEL else null
            is MethodCallExpr -> {
                val r=e.scope.orElse(null)?.let { roles(u,cls,method,it) }
                val n=e.arguments.size
                when(e.nameAsString) {
                    "withExistingParent" -> if(nativeProvider && (e.scope.isEmpty || (e.scope.get() as? ThisExpr)?.typeName?.isEmpty==true) && n==2) Role.MODEL else null
                    "texture" -> if(r==Role.MODEL && n==2) Role.MODEL else null
                    "transforms" -> if(r==Role.MODEL && n==0) Role.DISPLAY else null
                    "transform" -> if(r==Role.DISPLAY && n==1 && slot(e.arguments[0])) Role.VECTORS else null
                    "rotation","translation" -> if(r==Role.VECTORS && n==3) Role.VECTORS else null
                    "scale" -> if(r==Role.VECTORS && (n==1 || n==3)) Role.VECTORS else null
                    "end" -> if(n!=0)null else when(r) { Role.DISPLAY->Role.MODEL;Role.VECTORS->Role.DISPLAY;null,Role.MODEL->null }
                    else -> null
                }
            }
            else->null
        }
    }
    private fun slot(e:Expression):Boolean=e is FieldAccessExpr && (e.scope as? NameExpr)?.nameAsString=="ItemDisplayContext" && e.nameAsString in slots

    private fun run(root:Path,write:Boolean):PassResult {
        val java=root.resolve("src/main/java")
        if(!Files.isDirectory(java,NOFOLLOW_LINKS))return PassResult(name,emptyList())
        val files=Files.walk(java).use { s->s.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList() }
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val plans=linkedMapOf<Path,String>()
        val changes=mutableListOf<Change>()
        val deferred=mutableListOf<ReportNote>()
        fun reject(file:Path,why:String)=PassResult(name,emptyList(),errors=listOf("Unproved Forge model transform ($why): $file"))
        for(file in files){
            val before=file.readText()
            if(source !in before || ".transform(" !in before)continue
            val parsed=parser.parse(before)
            if(!parsed.isSuccessful || parsed.result.isEmpty)return reject(file,"parse")
            val u=parsed.result.get()
            val imported=imports(u,source).singleOrNull() ?: continue
            val owner=u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val modelOffers=u.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString=="transform" && call.arguments.any { a -> a.toString().startsWith("ItemDisplayContext.") }
            }
            if(modelOffers.isEmpty())continue
            val verified=modelOffers.filter { c ->
                val method=c.findAncestor(MethodDeclaration::class.java).orElse(null)
                method!=null && method.parentNode.orElse(null)===owner &&
                    c.scope.orElse(null)?.let { roles(u,owner,method,it)==Role.DISPLAY }==true
            }
            if(verified.isEmpty()) {
                deferred+=ReportNote("Deferred typed model owner","${root.relativize(file)} requires a verified Forge ModelBuilder source path; no transform rewritten")
                continue
            }
            if(verified.size!=modelOffers.size ||
                verified.any { it.arguments.size!=1 || !slot(it.arguments[0]) || it.typeArguments.isPresent })
                return reject(file,"mixed or unknown transform slots")
            val nativeNames=modelTypes.map { it.substringAfterLast('.') }.toSet()+setOf("ItemDisplayContext","TransformType","ItemModelProvider")
            if(u.imports.any { it.isStatic && (it.isAsterisk || it.nameAsString.startsWith("$source.")) } ||
                u.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier=="TransformType" } ||
                u.findAll(TypeDeclaration::class.java).any { it.nameAsString in nativeNames } ||
                u.findAll(VariableDeclarator::class.java).any { it.nameAsString in nativeNames } ||
                u.findAll(Parameter::class.java).any { it.nameAsString in nativeNames } ||
                u.findAll(TypeParameter::class.java).any { it.nameAsString in nativeNames } ||
                u.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).any { it.nameAsString in nativeNames } ||
                u.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString=="ItemDisplayContext" } ||
                u.findAll(NameExpr::class.java).count { it.nameAsString=="ItemDisplayContext" }!=verified.size)
                return reject(file,"mixed or shadowed native display owner")
            val edits=mutableListOf<Edit>()
            val lines=before.split('\n')
            fun edit(n:Node, expected:String, dest:String):Boolean {
                val q=n.range.orElse(null) ?: return false
                val x=lines.take(q.begin.line-1).sumOf { it.length+1 }+q.begin.column-1
                val y=lines.take(q.end.line-1).sumOf { it.length+1 }+q.end.column
                if(x !in 0 until y || y>before.length || before.substring(x,y)!=expected)return false
                edits+=Edit(x,y,dest);return true
            }
            if(!edit(imported.name,source,target))return reject(file,"exact import")
            for(call in verified){
                val ctx=call.arguments[0].asFieldAccessExpr()
                if(!edit(ctx.scope,"ItemDisplayContext","TransformType"))return reject(file,"exact enum scope")
                changes+=Change(file,ctx.range.orElseThrow().begin.line,"Preserve the exact native model display slot and all authored vectors",
                     "ItemDisplayContext.${ctx.nameAsString}","TransformType.${ctx.nameAsString}",Confidence.HIGH,"forge1192-model-display")
            }
            var out=before
            for(change in edits.sortedByDescending { it.from })out=out.replaceRange(change.from,change.to,change.after)
            if(!parser.parse(out).isSuccessful)return reject(file,"generated Java parse")
            plans[file]=out
        }
        if(write)plans.forEach { (f,b)->f.writeText(b) }
        return PassResult(name,changes,notes=deferred)
    }
}
