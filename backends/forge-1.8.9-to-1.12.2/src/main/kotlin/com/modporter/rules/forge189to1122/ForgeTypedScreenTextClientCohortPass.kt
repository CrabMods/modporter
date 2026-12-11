package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedScreenTextClientCohortPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(screen,"native screen title and player role",emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare, stagedOwner=screen,
    explicitDescription="Preserve native client-screen font, common String lookup and player-close roles" to
        "Both pinned compilers bind every migrated field and native consumer in the same source unit."
) {
    companion object {
        const val profile="forge1122-typed-native-screen-text-client-cohort-v1"
        private const val screen="net.minecraft.client.gui.GuiScreen"
        private const val font="net.minecraft.client.gui.FontRenderer"
        private const val client="net.minecraft.client.Minecraft"
        private const val player="net.minecraft.client.entity.EntityPlayerSP"
        private const val string="java.lang.String"
        private const val oldLoc="net.minecraft.util.StatCollector"
        private const val newLoc="net.minecraft.util.text.translation.I18n"
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val ln:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)
        private fun prepare(planner:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(src.values.none{"\\u" in it}) { "Escaped Java is outside the screen text/source cohort" }
            val before=try{
                planner.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}
            }catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{planner.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write || before.size==1) { "A screen text/client cohort permits one edited source unit" }
            val staged=src.toMutableMap()
            val expected=before.mapValues{(p,v)->
                val edits=v.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(a,b)->a.b>b.a})
                staged[p]=StringBuilder(src.getValue(p)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                v.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.role}.sortedBy{it.first}
            }
            planner.analyze(staged,listOf(target),"target"){g->
                require(g.associate{it.file to inspect(it,staged.getValue(it.file),true).sites.map{s->s.a to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}==expected) { "Target screen field or consumer descriptor changed" }
            }
            return before.map{(p,v)->ForgeTypedRegistryFieldPlanner.Prepared(p,staged.getValue(p),v.sites.map(Site::ln))}
        }

        private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,s:String,target:Boolean):Proof=with(scope){
            val loc=if(target)newLoc else oldLoc
            val fontName=if(target)"fontRenderer" else "fontRendererObj"
            val playerName=if(target)"player" else "thePlayer"
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
            fun field(e:Element?,owner:String,name:String,type:String,visibility:Modifier)=
                e is VariableElement && e.kind==ElementKind.FIELD && stock(e.enclosingElement,owner) &&
                e.simpleName.contentEquals(name) && e.asType().toString()==type && e.modifiers==setOf(visibility)
            fun note(p:TreePath,t:Tree,from:String,to:String,role:String){
                if(a(t)<0 || b(t)<=a(t) || b(t)>s.length || !s.regionMatches(b(t)-from.length,from,0,from.length))
                    hold(t,"Missing exact native screen field source token")
                allowed.add(p.leaf);sites+=Site(a(t),ln(t),role)
                if(!target)edits+=Edit(b(t)-from.length,b(t),to)
            }
            fun thisName(t:Tree)=t is IdentifierTree || t is MemberSelectTree && t.expression.toString()=="this"
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val m=trees.getElement(p) as? ExecutableElement
                    val select=t.methodSelect as? MemberSelectTree
                    if(m!=null && select!=null && t.typeArguments.isEmpty()){
                        val q=TreePath(TreePath(p,select),select.expression)
                        val owner=m.enclosingElement
                        val signature=m.parameters.map{it.asType().toString()} to m.returnType.toString()
                        val name=m.simpleName.toString()
                        if(stock(owner,font) && m.modifiers==setOf(Modifier.PUBLIC) &&
                            name in setOf("getUnicodeFlag","setUnicodeFlag","drawString") &&
                            field(trees.getElement(q),screen,fontName,font,Modifier.PROTECTED)){
                            val wanted=when(name){
                                "getUnicodeFlag"->emptyList<String>() to "boolean"
                                "setUnicodeFlag"->listOf("boolean") to "void"
                                else->listOf(string,"int","int","int") to "int"
                            }
                            if(signature!=wanted || !thisName(q.leaf))hold(t,"Open protected-font consumer is outside the exact screen roles")
                            note(q,q.leaf,fontName,"fontRenderer","font:$name")
                        } else if(stock(owner,player) && name=="closeScreen" && signature==(emptyList<String>() to "void") &&
                            m.modifiers==setOf(Modifier.PUBLIC) && field(trees.getElement(q),client,playerName,player,Modifier.PUBLIC)){
                            val f=q.leaf as? MemberSelectTree ?:hold(t,"Native player needs an explicit stock Minecraft receiver")
                            val mc=TreePath(q,f.expression)
                            if(!thisName(mc.leaf) || !field(trees.getElement(mc),screen,"mc",client,Modifier.PUBLIC))
                                hold(t,"Open client receiver is outside this screen role")
                            note(q,f,playerName,"player","player:closeScreen")
                        } else if(stock(owner,loc) && name=="translateToLocal" && signature==(listOf(string) to string) &&
                            m.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC)){
                            val key=(t.arguments.singleOrNull() as? LiteralTree)?.value as? String
                            if(!stock(trees.getElement(q),loc) || key.isNullOrEmpty() || !Regex("[a-z0-9_.-]+").matches(key))
                                hold(t,"Expected the native type-qualified lookup of an exact literal key")
                            val qtext=s.substring(a(q.leaf),b(q.leaf))
                            note(q,q.leaf,qtext,newLoc,"text:$key")
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            if(sites.map{it.role.substringBefore(':')}.toSet()!=setOf("font","text","player"))
                hold(unit,"All three statically bound screen roles must be present in one Java unit")
            if(!target)unit.imports.filter{!it.isStatic && it.qualifiedIdentifier.toString()==oldLoc}.forEach{i->
                allowed.add(i.qualifiedIdentifier);edits+=Edit(a(i),b(i),"")
            }
            object:TreePathScanner<Unit,Unit>(){
                private fun guard(t:Tree){
                    val e=trees.getElement(currentPath)
                    if(t !in allowed && (stock(e,loc) || field(e,screen,fontName,font,Modifier.PROTECTED) ||
                        field(e,client,playerName,player,Modifier.PUBLIC)))hold(t,"A native role escapes the exact screen source cohort")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){guard(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){guard(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            Proof(edits,sites)
        }
    }
}
