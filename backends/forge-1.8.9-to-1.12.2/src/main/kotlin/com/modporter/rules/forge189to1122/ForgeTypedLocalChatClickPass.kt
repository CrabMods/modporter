package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedLocalChatClickPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(old.trans,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,stagedOwner=new.trans,
    explicitDescription="Preserve a click payload on a locally owned translation component" to
        "Both compilers prove exact native allocation, direct style mutation and scalar click value only; no command is sent or executed."
){
    companion object {
        const val profile="forge1122-typed-local-chat-click-v1"
        private data class Names(val trans:String,val base:String,val style:String,val format:String,val getter:String,val click:String,val setClick:String,val getClick:String)
        private val old=Names("net.minecraft.util.ChatComponentTranslation","net.minecraft.util.ChatComponentStyle",
            "net.minecraft.util.ChatStyle","net.minecraft.util.EnumChatFormatting","getChatStyle","net.minecraft.event.ClickEvent","setChatClickEvent","getChatClickEvent")
        private val new=Names("net.minecraft.util.text.TextComponentTranslation","net.minecraft.util.text.TextComponentBase",
            "net.minecraft.util.text.Style","net.minecraft.util.text.TextFormatting","getStyle","net.minecraft.util.text.event.ClickEvent","setClickEvent","getClickEvent")
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)
        private data class Local(val tree:Tree,val boundary:Tree,var clicks:Int=0,var observations:Int=0)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,a:Path,b:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the local chat-click profile"}
            val pre=try{p.analyze(src,listOf(a),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(b),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(pre.isEmpty())return emptyList()
            require(!write||pre.size==1){"One edited Java unit is required for local chat click"}
            val after=src.toMutableMap()
            val expected=pre.mapValues{(f,r)->
                val edits=r.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(l,v)->l.b>v.a})
                after[f]=StringBuilder(src.getValue(f)).apply{
                    edits.asReversed().forEach{replace(it.a,it.b,it.text)}
                }.toString()
                r.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.role}.sortedBy{it.first}
            }
            p.analyze(after,listOf(b),"target"){g->
                val actual=g.associate{it.file to inspect(it,after.getValue(it.file),true).sites.map{s->s.a to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"The target did not preserve the attributed local component roles and spans"}
            }
            return pre.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,after.getValue(path),r.sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val n=if(target)new else old
            val pairs=mapOf(n.trans to new.trans,n.format to new.format,n.click to new.click)
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            val allowedType=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val allowedValue=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val locals=mutableMapOf<Element,Local>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
            fun edit(t:Tree,from:String,to:String,suffix:Boolean=false){
                val end=b(t);val start=if(suffix)end-from.length else a(t)
                if(start<0||end !in (start+1)..text.length||text.substring(start,end)!=from)hold(t,"Missing exact local chat token")
                if(!target&&from!=to)edits+=Edit(start,end,to)
            }
            fun allow(t:Tree){allowedType+=t;if(t is MemberSelectTree)allow(t.expression)}
            val imports=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString() in pairs}
                .associateBy{it.qualifiedIdentifier.toString()}
            fun type(t:Tree,p:TreePath,expected:String){
                if(!stock(trees.getElement(p),expected))hold(t,"Expected exact native chat type qualifier")
                val host=expected
                val dest=pairs.getValue(host)
                val short=host.substringAfterLast('.')
                when(t.toString()){
                    expected->edit(t,expected,dest)
                    short->{
                        if(host !in imports)hold(t,"Short chat type requires the explicit native import")
                        val shortDest=dest.substringAfterLast('.')
                        edit(t,short,shortDest)
                    }
                    else->hold(t,"Unsupported native chat type qualification")
                }
                allow(t)
            }
            fun call(e:Element?,owner:String,name:String,args:List<String>,ret:String,static:Boolean=false)=
                e is ExecutableElement&&stock(e.enclosingElement,owner)&&e.simpleName.contentEquals(name)&&
                    e.parameters.map{it.asType().toString()}==args&&e.returnType.toString()==ret&&
                    e.modifiers==(if(static)setOf(Modifier.PUBLIC,Modifier.STATIC) else setOf(Modifier.PUBLIC))
            object:TreePathScanner<Unit,Unit>(){
                override fun visitVariable(t:VariableTree,u:Unit?){
                    val p=currentPath;val ty=t.type ?: return super.visitVariable(t,u)
                    val tp=TreePath(p,ty)
                    if(stock(trees.getElement(tp),n.trans)){
                        val e=trees.getElement(p)
                        val ctor=t.initializer as? NewClassTree
                        if(e?.kind!=ElementKind.LOCAL_VARIABLE || p.parentPath?.leaf !is BlockTree || ctor==null ||
                            ctor.classBody!=null || ctor.enclosingExpression!=null || ctor.typeArguments.isNotEmpty())
                            hold(t,"Translation component must be an owned local native allocation")
                        val cp=TreePath(p,ctor)
                        val ctorElement=trees.getElement(cp) as? ExecutableElement
                        if(ctorElement==null || !stock(ctorElement.enclosingElement,n.trans) ||
                            ctorElement.parameters.map{it.asType().toString()}!=listOf("java.lang.String","java.lang.Object[]") ||
                            ctorElement.modifiers!=setOf(Modifier.PUBLIC) || !ctorElement.isVarArgs ||
                            ctor.arguments.size !in 1..2 || (ctor.arguments[0] as? LiteralTree)?.value !is String ||
                            ctor.arguments.drop(1).any{trees.getTypeMirror(TreePath(cp,it)).kind!=TypeKind.INT})
                            hold(ctor,"Translation requires a literal key and zero arguments or one exact primitive int")
                        type(ty,tp,n.trans);type(ctor.identifier,TreePath(cp,ctor.identifier),n.trans)
                        locals[e]=Local(t,p.parentPath.leaf)
                        sites+=Site(a(ctor),ln(ctor),"allocate-"+ctor.arguments.size)
                    }
                    super.visitVariable(t,u)
                }
            }.scan(unit,null)
            if(locals.isEmpty())return Proof(emptyList(),emptyList())
            imports.forEach{(q,d)->allow(d.qualifiedIdentifier);edit(d.qualifiedIdentifier,q,pairs.getValue(q))}

            object:TreePathScanner<Unit,Unit>(){
                private fun local(t:Tree,p:TreePath):Local? {
                    val v=t as? IdentifierTree ?: return null
                    val l=locals[trees.getElement(p)] ?: return null
                    val ancestry=generateSequence(p.parentPath){it.parentPath}.toList()
                    if(ancestry.none{it.leaf===l.boundary} ||
                        ancestry.takeWhile{it.leaf!==l.boundary}.any{it.leaf is ClassTree || it.leaf is LambdaExpressionTree || it.leaf is MethodTree})
                        hold(t,"Owned chat values cannot enter deferred execution or a nested class")
                    allowedValue+=v
                    return l
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val sel=t.methodSelect as? MemberSelectTree
                    if(sel!=null){
                        val sp=TreePath(p,sel)
                        val ex=sel.expression as? MethodInvocationTree
                        val exSel=ex?.methodSelect as? MemberSelectTree
                        val xp=ex?.let{TreePath(sp,it)}
                        val xs=exSel?.let{TreePath(xp,it)}
                        if(xs!=null && call(trees.getElement(sp),n.style,n.setClick,listOf(n.click),n.style)){
                            val gets=exSel.expression as? MethodInvocationTree ?: hold(t,"Click mutation requires a direct native colour chain")
                            val gs0=gets.methodSelect as? MemberSelectTree ?: hold(t,"Missing native component getter")
                            val gs=TreePath(TreePath(xs,gets),gs0)
                            val l=local(gs0.expression,TreePath(gs,gs0.expression))
                            if(l!=null){
                                if(!call(trees.getElement(xs),n.style,"setColor",listOf(n.format),n.style)||
                                    !call(trees.getElement(gs),n.base,n.getter,emptyList(),n.style)||
                                    t.typeArguments.isNotEmpty()||ex.typeArguments.isNotEmpty()||gets.typeArguments.isNotEmpty()||
                                    p.parentPath?.leaf !is ExpressionStatementTree)
                                    hold(t,"Expected exact native component, style and click chain")
                                val color=ex.arguments.single() as? MemberSelectTree ?: hold(t,"Expected native RED selection")
                                val fp=TreePath(xp,color);val cs=trees.getElement(fp) as? VariableElement
                                if(cs?.kind!=ElementKind.ENUM_CONSTANT||!stock(cs.enclosingElement,n.format)||!cs.simpleName.contentEquals("RED"))
                                    hold(color,"Expected exact native RED selection")
                                type(color.expression,TreePath(fp,color.expression),n.format)
                                val click=t.arguments.single() as? NewClassTree ?: hold(t,"Expected fresh native click value")
                                val cp=TreePath(p,click);val ctor=trees.getElement(cp) as? ExecutableElement
                                if(ctor==null||!stock(ctor.enclosingElement,n.click)||ctor.modifiers!=setOf(Modifier.PUBLIC)||
                                    ctor.parameters.map{it.asType().toString()}!=listOf(n.click+".Action","java.lang.String")||
                                    click.classBody!=null || click.enclosingExpression!=null || click.typeArguments.isNotEmpty()||
                                    click.arguments.size!=2 || (click.arguments[1] as? LiteralTree)?.value !is String)
                                    hold(click,"Expected a stock click allocation with literal value")
                                val act=click.arguments[0] as? MemberSelectTree ?: hold(click,"Expected exact native action")
                                val ap=TreePath(cp,act);val ae=trees.getElement(ap) as? VariableElement
                                val aq=act.expression as? MemberSelectTree ?: hold(act,"Use the declaring click type for the action")
                                val aqp=TreePath(ap,aq)
                                if(ae?.kind!=ElementKind.ENUM_CONSTANT || !stock(ae.enclosingElement,n.click+".Action")||
                                    !ae.simpleName.contentEquals("RUN_COMMAND")||!stock(trees.getElement(aqp),n.click+".Action"))
                                    hold(act,"Only the verified literal RUN_COMMAND payload is supported")
                                type(aq.expression,TreePath(aqp,aq.expression),n.click)
                                type(click.identifier,TreePath(cp,click.identifier),n.click)
                                edit(gs0,n.getter,new.getter,true);edit(sel,n.setClick,new.setClick,true)
                                l.clicks++;sites+=Site(a(t),ln(t),"click-set")
                            }
                        }else if(xs!=null&&call(trees.getElement(sp),n.click,"getValue",emptyList(),"java.lang.String")&&
                            call(trees.getElement(xs),n.style,n.getClick,emptyList(),n.click)){
                            val gets=exSel.expression as? MethodInvocationTree ?: hold(t,"Click read requires a direct native style")
                            val gs0=gets.methodSelect as? MemberSelectTree ?: hold(t,"Missing native component getter")
                            val gs=TreePath(TreePath(xs,gets),gs0)
                            val l=local(gs0.expression,TreePath(gs,gs0.expression))
                            if(l!=null){
                                if(!call(trees.getElement(gs),n.base,n.getter,emptyList(),n.style)||
                                    t.typeArguments.isNotEmpty()||ex.typeArguments.isNotEmpty()||gets.typeArguments.isNotEmpty()||
                                    p.parentPath?.leaf !is ReturnTree)
                                    hold(t,"Only a direct scalar click-value return is supported")
                                edit(gs0,n.getter,new.getter,true);edit(exSel,n.getClick,new.getClick,true)
                                l.observations++;sites+=Site(a(t),ln(t),"click-value")
                            }
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
                private fun seen(t:Tree){
                    val e=trees.getElement(currentPath)
                    if(e in locals && t !in allowedValue)hold(t,"Owned translation component escapes its click/scalar operations")
                    if(pairs.keys.any{stock(e,it)} && t !in allowedType)
                        hold(t,"Unrelated native chat type in this unit would be changed")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){seen(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){seen(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            locals.values.forEach{if(it.clicks!=1||it.observations!=1)hold(it.tree,"A local allocation needs exactly one native click mutation and scalar return")}
            return Proof(edits,sites)
        }
    }
}
