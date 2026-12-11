package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedLocalChatColourPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(old.trans,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,stagedOwner=new.trans,
    explicitDescription="Preserve colour on a locally owned translation component with a scalar colour result" to
        "Dual compiler binding limits the change to native allocation, a primitive colour selection and same-component comparison."
){
    companion object {
        const val profile="forge1122-typed-local-chat-colour-v1"
        private data class Names(val trans:String,val base:String,val style:String,val format:String,val getter:String)
        private val old=Names("net.minecraft.util.ChatComponentTranslation","net.minecraft.util.ChatComponentStyle",
            "net.minecraft.util.ChatStyle","net.minecraft.util.EnumChatFormatting","getChatStyle")
        private val new=Names("net.minecraft.util.text.TextComponentTranslation","net.minecraft.util.text.TextComponentBase",
            "net.minecraft.util.text.Style","net.minecraft.util.text.TextFormatting","getStyle")
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)
        private data class Local(val tree:Tree,val boundary:Tree,var colors:Int=0,var observations:Int=0)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,a:Path,b:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the local chat-colour profile"}
            val pre=try{p.analyze(src,listOf(a),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(b),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(pre.isEmpty())return emptyList()
            require(!write||pre.size==1){"One edited Java unit is required for local chat colour"}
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
            val pairs=mapOf(n.trans to new.trans,n.format to new.format)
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
                        val called=trees.getElement(sp)
                        val styleGet=sel.expression as? MethodInvocationTree
                        if(styleGet!=null&&call(called,n.style,"setColor",listOf(n.format),n.style)){
                            val gp=TreePath(sp,styleGet)
                            val getSel=styleGet.methodSelect as? MemberSelectTree
                            if(getSel!=null){
                                val gs=TreePath(gp,getSel)
                                val l=local(getSel.expression,TreePath(gs,getSel.expression))
                                if(l!=null){
                                    if(!call(trees.getElement(gs),n.base,n.getter,emptyList(),n.style)||
                                        styleGet.arguments.isNotEmpty()||styleGet.typeArguments.isNotEmpty()||
                                        t.typeArguments.isNotEmpty() || p.parentPath?.leaf !is ExpressionStatementTree)
                                        hold(t,"Only direct native style colour statements are permitted")
                                    val color=t.arguments.single() as? MemberSelectTree ?: hold(t,"Expected a qualified native color")
                                    val fp=TreePath(p,color);val symbol=trees.getElement(fp) as? VariableElement
                                    if(symbol?.kind!=ElementKind.ENUM_CONSTANT||!stock(symbol.enclosingElement,n.format)||
                                        symbol.simpleName.toString() !in setOf("RED","DARK_GREEN"))
                                        hold(color,"Only independently verified stock colour constants are admitted")
                                    type(color.expression,TreePath(fp,color.expression),n.format)
                                    edit(getSel,n.getter,new.getter,true)
                                    l.colors++;sites+=Site(a(t),ln(t),"color-"+symbol.simpleName)
                                }
                            }
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
                override fun visitBinary(t:BinaryTree,u:Unit?){
                    if(t.kind==Tree.Kind.EQUAL_TO || t.kind==Tree.Kind.NOT_EQUAL_TO){
                        if(!comparison(t.leftOperand,t.rightOperand)) comparison(t.rightOperand,t.leftOperand)
                    }
                    super.visitBinary(t,u)
                }
                private fun comparison(observation:ExpressionTree, constant:ExpressionTree):Boolean {
                    val colorRead=observation as? MethodInvocationTree ?: return false
                    val colorSelect=colorRead.methodSelect as? MemberSelectTree ?: return false
                    val getter=colorSelect.expression as? MethodInvocationTree ?: return false
                    val getterSel=getter.methodSelect as? MemberSelectTree ?: return false
                    val p=currentPath
                    val c=TreePath(TreePath(p,colorRead),colorSelect)
                    val gs=TreePath(TreePath(c,getter),getterSel)
                    if(!call(trees.getElement(c),n.style,"getColor",emptyList(),n.format) ||
                        !call(trees.getElement(gs),n.base,n.getter,emptyList(),n.style))return false
                    val l=local(getterSel.expression,TreePath(gs,getterSel.expression)) ?: return false
                    if(colorRead.arguments.isNotEmpty() || getter.arguments.isNotEmpty() ||
                        colorRead.typeArguments.isNotEmpty() || getter.typeArguments.isNotEmpty())
                        hold(colorRead,"Only direct native colour observations are allowed")
                    val color=constant as? MemberSelectTree ?: hold(constant,"Colour observations require an exact qualified native color")
                    val fp=TreePath(p,color);val symbol=trees.getElement(fp) as? VariableElement
                    if(symbol?.kind!=ElementKind.ENUM_CONSTANT||!stock(symbol.enclosingElement,n.format)||
                        symbol.simpleName.toString() !in setOf("RED","DARK_GREEN"))
                        hold(color,"Only independently verified stock colour constants are admitted")
                    type(color.expression,TreePath(fp,color.expression),n.format)
                    edit(getterSel,n.getter,new.getter,true)
                    l.observations++;sites+=Site(a(colorRead),ln(colorRead),"compare-"+symbol.simpleName)
                    return true
                }
                private fun seen(t:Tree){
                    val e=trees.getElement(currentPath)
                    if(e in locals && t !in allowedValue)hold(t,"Owned translation component escapes its colour/scalar operations")
                    if(pairs.keys.any{stock(e,it)} && t !in allowedType)
                        hold(t,"Unrelated native chat type in this unit would be changed")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){seen(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){seen(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            locals.values.forEach{if(it.colors==0||it.observations==0)hold(it.tree,"A local allocation needs both direct native colour and scalar colour observations")}
            return Proof(edits,sites)
        }
    }
}
