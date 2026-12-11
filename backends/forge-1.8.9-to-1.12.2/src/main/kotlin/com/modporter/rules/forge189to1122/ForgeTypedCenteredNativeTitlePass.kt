package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedCenteredNativeTitlePass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(screen,"native centered translated title",emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare, stagedOwner=screen,
    explicitDescription="Move the exact centered title's font and common translation together" to
        "Both compilers prove the native consumer, protected font and String lookup argument roles."
) {
    companion object {
        const val profile = "forge1122-typed-native-centered-translated-title-v1"
        private const val screen="net.minecraft.client.gui.GuiScreen"
        private const val gui="net.minecraft.client.gui.Gui"
        private const val font="net.minecraft.client.gui.FontRenderer"
        private const val oldTranslation="net.minecraft.util.StatCollector"
        private const val newTranslation="net.minecraft.util.text.translation.I18n"
        private const val javaString="java.lang.String"
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val key:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)
        private fun prepare(planner:ForgeTypedRegistryFieldPlanner,sources:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none{"\\u" in it}) { "Escaped Java is outside the exact native title cohort" }
            val plan=try{
                planner.analyze(sources,listOf(old),"old"){ g->g.associate {it.file to scan(it,sources.getValue(it.file),false)} }
            } catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{planner.analyze(sources,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(plan.isEmpty())return emptyList()
            require(!write || plan.size==1) { "Only one exact native title file is written" }
            val staged=sources.toMutableMap()
            val expected=plan.mapValues{(p,proof)->
                val edits=proof.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(a,b)->a.b>b.a})
                staged[p]=StringBuilder(sources.getValue(p)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                proof.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.key}
            }
            planner.analyze(staged,listOf(target),"target"){g->
                require(g.associate{scope->scope.file to scan(scope,staged.getValue(scope.file),true).sites.map{it.a to it.key}}
                    .filterValues{it.isNotEmpty()}==expected) { "Target changed the native centered title roles" }
            }
            return plan.map{(p,proof)->ForgeTypedRegistryFieldPlanner.Prepared(p,staged.getValue(p),proof.sites.map(Site::line))}
        }
        private fun scan(scope:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(scope){
            val translate=if(target)newTranslation else oldTranslation
            val fieldName=if(target)"fontRenderer" else "fontRendererObj"
            val sites=mutableListOf<Site>(); val edits=mutableListOf<Edit>()
            val permitted=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun line(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
            fun span(t:Tree,offset:Int,replacement:String){
                if(a(t)<0 || b(t)<=a(t) || b(t)>text.length || offset<a(t) || offset>=b(t))hold(t,"No exact title token range")
                if(!target)edits+=Edit(offset,b(t),replacement)
            }
            fun fontField(p:TreePath):Boolean{
                val f=trees.getElement(p) as? VariableElement ?:return false
                return f.kind==ElementKind.FIELD && f.simpleName.contentEquals(fieldName) &&
                    stock(f.enclosingElement,screen) && f.asType().toString()==font && f.modifiers==setOf(Modifier.PROTECTED)
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val consumer=trees.getElement(p) as? ExecutableElement
                    if(consumer!=null && stock(consumer.enclosingElement,gui) &&
                        consumer.simpleName.contentEquals("drawCenteredString") && consumer.modifiers==setOf(Modifier.PUBLIC) &&
                        consumer.returnType.kind==TypeKind.VOID &&
                        consumer.parameters.map{it.asType().toString()}==listOf(font,javaString,"int","int","int") && t.arguments.size==5){
                        val lhs=t.arguments[0]; val rhs=t.arguments[1] as? MethodInvocationTree
                        val fp=TreePath(p,lhs); val tp=rhs?.let{TreePath(p,it)}
                        val nativeFont=fontField(fp)
                        val lookup=tp?.let{trees.getElement(it) as? ExecutableElement}
                        val nativeLookup=lookup!=null && stock(lookup.enclosingElement,translate) &&
                            lookup.simpleName.contentEquals("translateToLocal") && lookup.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                            lookup.returnType.toString()==javaString && lookup.parameters.map{it.asType().toString()}==listOf(javaString)
                        if(nativeFont || nativeLookup){
                            val qualifier=t.methodSelect
                            if(!nativeLookup || !nativeFont || rhs==null ||
                                !(lhs is IdentifierTree || lhs is MemberSelectTree && lhs.expression.toString()=="this") ||
                                !(qualifier is IdentifierTree || qualifier is MemberSelectTree && qualifier.expression.toString()=="this"))
                                hold(t,"The exact native consumer needs both closed roles without an evaluated qualifier")
                            val member=rhs.methodSelect as? MemberSelectTree ?:hold(t,"Unqualified translation owner")
                            val ownerPath=TreePath(TreePath(tp,member),member.expression)
                            val key=(rhs.arguments.singleOrNull() as? LiteralTree)?.value as? String
                            if(!stock(trees.getElement(ownerPath),translate) || key.isNullOrEmpty() ||
                                !Regex("[a-z0-9_.-]+").matches(key) || rhs.typeArguments.isNotEmpty() || t.typeArguments.isNotEmpty())
                                hold(t,"Expected the exact type-qualified translation of a literal resource key")
                            if(!text.regionMatches(b(lhs)-fieldName.length,fieldName,0,fieldName.length))
                                hold(lhs,"Missing protected native font token")
                            span(lhs,b(lhs)-fieldName.length,"fontRenderer")
                            span(member.expression,a(member.expression),newTranslation)
                            permitted.add(lhs);permitted.add(member.expression)
                            sites+=Site(a(t),line(t),key)
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            if(!target)unit.imports.filter{!it.isStatic && it.qualifiedIdentifier.toString()==oldTranslation}.forEach{i->
                permitted.add(i.qualifiedIdentifier);span(i,a(i),"")
            }
            object:TreePathScanner<Unit,Unit>(){
                private fun guard(t:Tree){
                    if(t !in permitted && (stock(trees.getElement(currentPath),translate) ||
                        fontField(currentPath)))hold(t,"Outside exact centered-title role closure")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){guard(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){guard(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            Proof(edits,sites)
        }
    }
}
