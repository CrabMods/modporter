package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Stock ItemStack quantity transfer on a closed fresh graph; no inventories, item data or hooks are rewritten. */
internal class Forge1165OwnedStackTransferPass(private val marker:Path, private val children:Boolean=false, private val persistence:Boolean=false, private val handler:Boolean=false, private val stackability:Boolean=false):Pass {
    init { require(listOf(children,persistence,handler,stackability).count { it }<=1) }
    override val name=when {
        stackability -> "Forge typed owned native item stackability"
        handler -> "Forge typed owned stock item-handler persistence"
        persistence -> "Forge typed owned stock stack keyed persistence"
        children -> "Forge typed owned stock stack child tag"
        else -> "Forge typed owned stock stack transfer"
    }
    override val order=99
    private val active=when { stackability -> stackabilityProfile; handler -> handlerProfile; persistence -> persistProfile; children -> childProfile; else -> profile }
    private val nbt=children || persistence || handler || stackability
    override val registeredRuleIds=setOf(active)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val a:Int,val b:Int,val value:String)
    private data class Checked(val source:Snapshot,val edits:List<Edit>,val hits:List<RuleExecution.Match>,
                               val signatures:List<String>,val blocked:Boolean)

    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,execution:RuleExecution):Pair<List<Checked>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            val byUri=sources.associateBy { it.file.toUri() }
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val tr=Trees.instance(task)
            val packageName=if(old)"net.minecraft.item" else "net.minecraft.world.item"
            val names=mapOf("stack" to packageName+".ItemStack","items" to packageName+".Items",
                "item" to packageName+".Item") + if(nbt)
                mapOf("compound" to ("net.minecraft.nbt." + if(old)"CompoundNBT" else "CompoundTag"),
                    "tag" to ("net.minecraft.nbt." + if(old)"INBT" else "Tag")) +
                    (when {
                        handler -> mapOf("handler" to "net.minecraftforge.items.ItemStackHandler")
                        stackability -> mapOf("helper" to "net.minecraftforge.items.ItemHandlerHelper")
                        else -> emptyMap()
                    }) else emptyMap()
            val itemProvider=if(old)"net.minecraft.util.IItemProvider" else "net.minecraft.world.level.ItemLike"
            val native=names.mapValues { requireNotNull(task.elements.getTypeElement(it.value)) }
            require(native.values.all { tr.getPath(it)==null })
            val replacements=mapOf("stack" to "net.minecraft.world.item.ItemStack","items" to "net.minecraft.world.item.Items") +
                if(nbt)mapOf("compound" to "net.minecraft.nbt.CompoundTag") else emptyMap()
            val stackOps=native.getValue("stack").enclosedElements.filterIsInstance<ExecutableElement>()
            val saveOp=if(persistence)stackOps.single { e -> e.simpleName.toString() in setOf("write","save") &&
                e.parameters.map { it.asType().toString() }==listOf(names.getValue("compound")) &&
                e.returnType.toString()==names.getValue("compound") && Modifier.STATIC !in e.modifiers }.simpleName.toString() else ""
            val loadOp=if(persistence)stackOps.single { e -> e.simpleName.toString() in setOf("read","of") &&
                e.parameters.map { it.asType().toString() }==listOf(names.getValue("compound")) &&
                e.returnType.toString()==names.getValue("stack") && Modifier.STATIC in e.modifiers }.simpleName.toString() else ""
            val childOp=if(children) {
                val m=native.getValue("stack").enclosedElements.filterIsInstance<ExecutableElement>().map { it.simpleName.toString() }.toSet()
                listOf("getOrCreateChildTag","getOrCreateTagElement").single { it in m }
            } else ""
            val result=units.map { u ->
                val source=byUri.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val edits=mutableListOf<Edit>()
                val hits=mutableListOf<RuleExecution.Match>()
                val signatures=mutableListOf<String>()
                val scanned=mutableListOf<TreePath>()
                val supported=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val ownedVars=mutableSetOf<VariableElement>()
                val approvedRefs=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val checkedMethods=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>source.text.length)null else a.toInt() until b.toInt()
                }
                fun allowType(t:Tree,role:String):Boolean {
                    val r=span(t) ?:return false
                    val f=names.getValue(role)
                    if(source.text.substring(r) !in setOf(f,f.substringAfterLast('.')))return false
                    supported.add(t)
                    if(old)edits.add(Edit(r.first,r.last+1,replacements.getValue(role)))
                    return true
                }
                fun mark(t:Tree)=execution.match(active,source.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun bind(e:ExecutableElement?,owner:String,static:Boolean,params:List<String>,returns:String):Boolean =
                    e!=null && e.enclosingElement==native[owner] && tr.getPath(e)==null &&
                        !e.isVarArgs && e.typeParameters.isEmpty() && Modifier.PUBLIC in e.modifiers &&
                        (Modifier.STATIC in e.modifiers)==static && e.parameters.map { it.asType().toString() }==params &&
                        e.returnType.toString()==returns
                val stack=names.getValue("stack")
                fun isStockItem(p:TreePath):Boolean {
                    val t=p.leaf as? MemberSelectTree?:return false
                    val e=tr.getElement(p) as? VariableElement?:return false
                    val q=TreePath(p,t.expression)
                    return e.enclosingElement==native["items"] && tr.getElement(q)==native["items"] &&
                        e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) && tr.getPath(e)==null &&
                        e.asType().toString()==names.getValue("item") &&
                        t.identifier.toString() in (when {
                            stackability -> setOf("PAPER","STICK","BUCKET","IRON_SWORD")
                            handler -> setOf("PAPER")
                            persistence -> setOf("PAPER","STICK","BUCKET","IRON_SWORD")
                            children -> setOf("PAPER","STICK","IRON_SWORD")
                            else -> setOf("PAPER","BUCKET","IRON_SWORD")
                        }) &&
                        allowType(q.leaf,"items")
                }
                fun selector(path:TreePath,name:String,owner:String,params:List<String>,returns:String,static:Boolean=false):Pair<MethodInvocationTree,TreePath>? {
                    val t=path.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(path,s)
                    val e=tr.getElement(sp) as? ExecutableElement
                    if(t.typeArguments.isNotEmpty() || s.identifier.toString()!=name || !bind(e,owner,static,params,returns))return null
                    return t to TreePath(sp,s.expression)
                }
                fun marker(path:TreePath):Boolean {
                    val t=path.leaf as? MethodInvocationTree ?:return false
                    val s=t.methodSelect as? MemberSelectTree ?:return false
                    val e=tr.getElement(TreePath(path,s)) as? ExecutableElement
                    if(stackability)return e!=null && e.enclosingElement==native["helper"] && e.simpleName.toString() in stackingPredicates
                    if(handler)return e!=null && e.enclosingElement==native["handler"] &&
                        e.simpleName.toString() in setOf("serializeNBT","deserializeNBT")
                    return e!=null && e.enclosingElement==native["stack"] &&
                        e.simpleName.toString() in (when { persistence -> setOf(loadOp,saveOp); children -> setOf(childOp); else -> setOf("grow","shrink","split") })
                }
                fun method(path:TreePath):Boolean {
                    val m=path.leaf as? MethodTree ?:return false
                    val block=m.body ?:return false
                    val methodBody=TreePath(path,block)
                    val locals=mutableSetOf<VariableElement>()
                    // Native split from an empty source may return ItemStack.EMPTY.
                    // The returned stack can be observed but is never mutated or split again.
                    val nodal=mutableSetOf<VariableElement>()
                    val containers=linkedMapOf<VariableElement,MutableSet<String>>()
                    val created=mutableSetOf<VariableElement>()
                    val pristinePositive=mutableSetOf<VariableElement>()
                    val stringType="java.lang.String"
                    val compound=names["compound"].orEmpty()
                    fun literalKey(t:Tree?):Boolean {
                        val v=(t as? LiteralTree)?.value as? String ?:return false
                        return v.length<=160 && v.none { it=='\u0000' || it.isSurrogate() }
                    }
                    fun known(p:TreePath):Boolean =
                        p.leaf is IdentifierTree && tr.getElement(p) in locals && approvedRefs.add(p.leaf)
                    fun constantKey(t:Tree?):String?=(t as? LiteralTree)?.value as? String
                    fun renameMethod(t:MethodInvocationTree,oldName:String,targetName:String):Boolean {
                        val sel=t.methodSelect as? MemberSelectTree?:return false
                        val area=span(sel)?:return false
                        val at=area.last+1-oldName.length
                        if(at<area.first || source.text.substring(at,area.last+1)!=oldName)return false
                        if(old && oldName!=targetName)edits.add(Edit(at,area.last+1,targetName))
                        return true
                    }
                    fun freshTag(p:TreePath):Boolean {
                        val node=p.leaf as? NewClassTree?:return false
                        val e=tr.getElement(p) as? ExecutableElement
                        return e?.kind==ElementKind.CONSTRUCTOR && bind(e,"compound",false,emptyList(),"void") &&
                            node.classBody==null && node.enclosingExpression==null &&
                            node.arguments.isEmpty() && node.typeArguments.isEmpty() && allowType(node.identifier,"compound")
                    }
                    fun saved(p:TreePath):Boolean {
                        val (t,q)=selector(p,saveOp,"stack",listOf(compound),compound)?:return false
                        if(tr.getElement(q) !in created || !known(q) || !freshTag(TreePath(p,t.arguments.single())) ||
                            !renameMethod(t,saveOp,"save"))return false
                        hits.add(mark(t));signatures.add("save")
                        return true
                    }
                    fun loaded(p:TreePath):Boolean {
                        val (t,q)=selector(p,loadOp,"stack",listOf(compound),stack,true)?:return false
                        if(tr.getElement(q)!=native["stack"] || !allowType(q.leaf,"stack") || !renameMethod(t,loadOp,"of"))return false
                        val sub=TreePath(p,t.arguments.single())
                        val (i,b)=selector(sub,"getCompound","compound",listOf(stringType),compound)?:return false
                        val owner=tr.getElement(b) as? VariableElement?:return false
                        if(b.leaf !is IdentifierTree || !literalKey(i.arguments.single()) ||
                            constantKey(i.arguments.single()) !in containers[owner].orEmpty() || !approvedRefs.add(b.leaf))return false
                        hits.add(mark(t));signatures.add("load")
                        return true
                    }
                    fun tagCall(p:TreePath):Boolean {
                        if(!children)return false
                        val t=p.leaf as? MethodInvocationTree?:return false
                        val (inv,q)=selector(p,childOp,"stack",listOf(stringType),compound)?:return false
                        if(tr.getElement(q) !in created || !known(q) || !literalKey(inv.arguments.single()))return false
                        val sel=t.methodSelect as? MemberSelectTree?:return false
                        val area=span(sel)?:return false
                        val at=area.last+1-childOp.length
                        if(at<area.first || source.text.substring(at,area.last+1)!=childOp)return false
                        if(old && childOp!="getOrCreateTagElement")edits.add(Edit(at,area.last+1,"getOrCreateTagElement"))
                        signatures.add("child")
                        hits.add(mark(t))
                        return true
                    }
                    fun ownedChild(p:TreePath):Boolean =
                        (p.leaf is IdentifierTree && tr.getElement(p) in nodal && approvedRefs.add(p.leaf)) || tagCall(p)
                    fun ownedRoot(p:TreePath):Boolean {
                        if(!children)return false
                        val (_,q)=selector(p,"getOrCreateTag","stack",emptyList(),compound)?:return false
                        return tr.getElement(q) in created && known(q)
                    }
                    fun count(p:TreePath):Boolean {
                        val (_,q)=selector(p,"getCount","stack",emptyList(),"int")?:return false
                        return known(q)
                    }
                    fun appendExpr(p:TreePath):Boolean {
                        val t=p.leaf
                        if(t is BinaryTree && t.kind in setOf(Tree.Kind.PLUS,Tree.Kind.MINUS)) {
                            return appendExpr(TreePath(p,t.leftOperand)) && appendExpr(TreePath(p,t.rightOperand))
                        }
                        return count(p)
                    }
                    fun dialedAmount(p:TreePath):Boolean {
                        if (tr.getTypeMirror(p)?.kind!=TypeKind.INT) return false
                        // A count observation from a known stack is explicitly owned; other int
                        // expressions must not mention any stack (verified by the whole-file use scan).
                        val t=p.leaf as? MethodInvocationTree
                        if ((t?.methodSelect as? MemberSelectTree)?.identifier?.toString()=="getCount")
                            return count(p)
                        return true
                    }
                    fun fresh(p:TreePath):Boolean {
                        val t=p.leaf as? NewClassTree?:return false
                        val e=tr.getElement(p) as? ExecutableElement?:return false
                        if(e.kind!=ElementKind.CONSTRUCTOR || t.classBody!=null || t.enclosingExpression!=null ||
                            t.typeArguments.isNotEmpty() || !bind(e,"stack",false,listOf(itemProvider,"int"),"void"))return false
                        return t.arguments.size==2 && allowType(t.identifier,"stack") &&
                            isStockItem(TreePath(p,t.arguments[0])) && dialedAmount(TreePath(p,t.arguments[1]))
                    }
                    fun step(p:TreePath,name:String,result:String):Boolean {
                        val (t,q)=selector(p,name,"stack",listOf("int"),result)?:return false
                        val owner=tr.getElement(q) as? VariableElement?:return false
                        if(owner !in created || (name=="split" && owner !in pristinePositive) ||
                            !known(q) || !dialedAmount(TreePath(p,t.arguments.single())))return false
                        pristinePositive.remove(owner)
                        signatures.add(name)
                        hits.add(mark(t))
                        return true
                    }
                    if(stackability) {
                        val helper=names.getValue("helper")
                        val tags=linkedMapOf<VariableElement,MutableSet<String>>()
                        val attachedTags=mutableSetOf<VariableElement>()
                        val attachedStacks=mutableSetOf<VariableElement>()
                        val stocks=mutableSetOf<VariableElement>()
                        fun exactFresh(p:TreePath):Boolean {
                            if(!fresh(p))return false
                            val n=((p.leaf as NewClassTree).arguments[1] as? LiteralTree)?.value as? Int ?:return false
                            return n in 1..64
                        }
                        fun arg(p:TreePath):Boolean {
                            val e=tr.getElement(p) as? VariableElement
                            if(e!=null && e in stocks && p.leaf is IdentifierTree) {
                                approvedRefs.add(p.leaf);return true
                            }
                            val s=p.leaf as? MemberSelectTree
                            if(e!=null && s!=null && e.enclosingElement==native["stack"] && e.kind==ElementKind.FIELD &&
                                e.simpleName.contentEquals("EMPTY") && e.asType().toString()==stack && tr.getPath(e)==null &&
                                e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL,Modifier.STATIC)) &&
                                tr.getElement(TreePath(p,s.expression))==native["stack"])return allowType(s.expression,"stack")
                            return exactFresh(p)
                        }
                        fun predicate(p:TreePath,depth:Int=0):Boolean {
                            if(depth>32)return false
                            val e=p.leaf
                            if(e is ParenthesizedTree)return predicate(TreePath(p,e.expression),depth+1)
                            if(e is BinaryTree && e.kind in setOf(Tree.Kind.CONDITIONAL_OR,Tree.Kind.CONDITIONAL_AND))
                                return predicate(TreePath(p,e.leftOperand),depth+1) && predicate(TreePath(p,e.rightOperand),depth+1)
                            val s=(e as? MethodInvocationTree)?.methodSelect as? MemberSelectTree ?:return false
                            val name=s.identifier.toString().takeIf { it in stackingPredicates } ?:return false
                            val (t,r)=selector(p,name,"helper",listOf(stack,stack),"boolean",static=true) ?:return false
                            if(tr.getElement(r)!=native["helper"] || r.leaf.toString() !in setOf(helper,helper.substringAfterLast('.')) ||
                                !t.arguments.all { arg(TreePath(p,it)) })return false
                            signatures.add("predicate:$name");hits.add(mark(t));return true
                        }
                        for((index,statement) in block.statements.withIndex()) {
                            val sp=TreePath(methodBody,statement)
                            when(statement) {
                                is VariableTree -> {
                                    val v=tr.getElement(sp) as? VariableElement ?:return false
                                    if(v.kind!=ElementKind.LOCAL_VARIABLE)return false
                                    val q=TreePath(sp,statement.initializer ?:return false)
                                    when(v.asType().toString()) {
                                        stack -> {
                                            if(!allowType(statement.type,"stack") || !exactFresh(q))return false
                                            stocks.add(v)
                                            signatures.add("owned-stack")
                                        }
                                        compound -> {
                                            if(!allowType(statement.type,"compound") || !freshTag(q))return false
                                            tags[v]=linkedSetOf()
                                            signatures.add("owned-tag")
                                        }
                                        else -> return false
                                    }
                                    ownedVars.add(v)
                                }
                                is ExpressionStatementTree -> {
                                    val q=TreePath(sp,statement.expression)
                                    val put=selector(q,"putInt","compound",listOf(stringType,"int"),"void")
                                    if(put!=null) {
                                        val (call,recv)=put
                                        val v=tr.getElement(recv) as? VariableElement ?:return false
                                        val k=constantKey(call.arguments[0]) ?:return false
                                        if(recv.leaf !is IdentifierTree || v in attachedTags || !literalKey(call.arguments[0]) ||
                                            tags[v]?.add(k)!=true || call.arguments[1] !is LiteralTree ||
                                            tr.getTypeMirror(TreePath(q,call.arguments[1]))?.kind!=TypeKind.INT)return false
                                        approvedRefs.add(recv.leaf);signatures.add("put:$k")
                                    } else {
                                        val (call,recv)=selector(q,"setTag","stack",listOf(compound),"void") ?:return false
                                        val stackV=tr.getElement(recv) as? VariableElement ?:return false
                                        val a=TreePath(q,call.arguments.single())
                                        val tag=tr.getElement(a) as? VariableElement ?:return false
                                        if(recv.leaf !is IdentifierTree || stackV !in stocks || !attachedStacks.add(stackV) ||
                                            a.leaf !is IdentifierTree || tag !in tags || !attachedTags.add(tag))return false
                                        approvedRefs.add(recv.leaf);approvedRefs.add(a.leaf)
                                        signatures.add("attach")
                                    }
                                }
                                is ReturnTree -> {
                                    if(index!=block.statements.lastIndex ||
                                        !predicate(TreePath(sp,statement.expression ?:return false)))return false
                                }
                                else -> return false
                            }
                        }
                        return block.statements.lastOrNull() is ReturnTree
                    }
                    if(handler) {
                        val handlerType=names.getValue("handler")
                        val sizes=linkedMapOf<VariableElement,Int>()
                        val modified=mutableSetOf<VariableElement>()
                        val restored=mutableSetOf<VariableElement>()
                        val shots=linkedMapOf<VariableElement,Pair<VariableElement,Int>>()
                        fun lookup(p:TreePath):VariableElement? {
                            val v=(tr.getElement(p) as? VariableElement)?.takeIf { p.leaf is IdentifierTree } ?:return null
                            if(v !in ownedVars)return null
                            approvedRefs.add(p.leaf)
                            return v
                        }
                        fun integer(t:Tree):Int?=(t as? LiteralTree)?.value as? Int
                        fun scalar(p:TreePath):Boolean {
                            val n=p.leaf
                            if(n is ParenthesizedTree)return scalar(TreePath(p,n.expression))
                            if(n is BinaryTree && n.kind in setOf(Tree.Kind.PLUS,Tree.Kind.CONDITIONAL_AND)) {
                                return scalar(TreePath(p,n.leftOperand)) && scalar(TreePath(p,n.rightOperand))
                            }
                            val slots=selector(p,"getSlots","handler",emptyList(),"int")
                            if(slots!=null) {
                                val h=lookup(slots.second)?.takeIf { it in restored } ?: return false
                                signatures.add("slots:"+sizes.getValue(h))
                                return true
                            }
                            val observable=selector(p,"getCount","stack",emptyList(),"int") ?:
                                selector(p,"isEmpty","stack",emptyList(),"boolean") ?:return false
                            val (at,receiver)=selector(observable.second,"getStackInSlot","handler",listOf("int"),stack) ?:return false
                            val h=lookup(receiver)?.takeIf { it in restored } ?:return false
                            val i=integer(at.arguments.single())?.takeIf { it in 0 until sizes.getValue(h) } ?:return false
                            signatures.add("observe:$i:"+observable.first.methodSelect.toString().substringAfterLast('.'))
                            return true
                        }
                        for((index,statement) in block.statements.withIndex()) {
                            val sp=TreePath(methodBody,statement)
                            when(statement) {
                                is VariableTree -> {
                                    val v=tr.getElement(sp) as? VariableElement ?:return false
                                    if(v.kind!=ElementKind.LOCAL_VARIABLE)return false
                                    val pp=TreePath(sp,statement.initializer ?:return false)
                                    if(v.asType().toString()==handlerType) {
                                        val c=pp.leaf as? NewClassTree ?:return false
                                        val e=tr.getElement(pp) as? ExecutableElement ?:return false
                                        if(c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                                            !bind(e,"handler",false,listOf("int"),"void") || e.kind!=ElementKind.CONSTRUCTOR)return false
                                        val size=integer(c.arguments.single())?.takeIf { it in 1..18 } ?:return false
                                        sizes[v]=size; signatures.add("construct:$size")
                                    } else if(v.asType().toString()==compound) {
                                        if(!allowType(statement.type,"compound"))return false
                                        val (call,rec)=selector(pp,"serializeNBT","handler",emptyList(),compound) ?:return false
                                        val origin=lookup(rec)?.takeIf { it in modified && it !in restored } ?:return false
                                        shots[v]=origin to sizes.getValue(origin)
                                        signatures.add("serialized:"+sizes.getValue(origin));hits.add(mark(call))
                                    } else return false
                                    ownedVars.add(v)
                                }
                                is ExpressionStatementTree -> {
                                    val pp=TreePath(sp,statement.expression)
                                    val set=selector(pp,"setStackInSlot","handler",listOf("int",stack),"void")
                                    if(set!=null) {
                                        val (call,rec)=set
                                        val h=lookup(rec)?.takeIf { it in sizes && it !in restored } ?:return false
                                        val i=integer(call.arguments[0])?.takeIf { it in 0 until sizes.getValue(h) } ?:return false
                                        val item=TreePath(pp,call.arguments[1])
                                        if(!fresh(item))return false
                                        val n=integer((item.leaf as NewClassTree).arguments[1])?.takeIf { it in 1..64 } ?:return false
                                        modified.add(h);signatures.add("store:$i:$n")
                                    } else {
                                        val (call,rec)=selector(pp,"deserializeNBT","handler",listOf(compound),"void") ?:return false
                                        val dst=lookup(rec)?.takeIf { it in sizes && it !in modified && it !in restored } ?:return false
                                        val arg=lookup(TreePath(pp,call.arguments.single())) ?:return false
                                        val (origin,size)=shots[arg] ?:return false
                                        if(dst==origin)return false
                                        sizes[dst]=size;restored.add(dst)
                                        signatures.add("restored:$size");hits.add(mark(call))
                                    }
                                }
                                is ReturnTree -> {
                                    if(index!=block.statements.lastIndex ||
                                        !scalar(TreePath(sp,statement.expression ?:return false)))return false
                                }
                                else -> return false
                            }
                        }
                        return restored.isNotEmpty() && block.statements.lastOrNull() is ReturnTree
                    }
                    for((index,statement) in block.statements.withIndex()) {
                        val sp=TreePath(methodBody,statement)
                        when(statement) {
                            is VariableTree -> {
                                val v=tr.getElement(sp) as? VariableElement?:return false
                                val p=TreePath(sp,statement.initializer?:return false)
                                if(nbt && v.asType().toString()==compound) {
                                    if(!allowType(statement.type,"compound"))return false
                                    if(persistence) {
                                        if(!freshTag(p))return false
                                        containers[v]=linkedSetOf()
                                    } else {
                                        if(!tagCall(p))return false
                                        nodal.add(v)
                                    }
                                    ownedVars.add(v)
                                    continue
                                }
                                if(v.asType().toString()!=stack || !allowType(statement.type,"stack"))return false
                                if(fresh(p)) {
                                    created.add(v)
                                    val initial=((p.leaf as NewClassTree).arguments[1] as? LiteralTree)?.value
                                    if(initial is Int && initial>0)pristinePositive.add(v)
                                    if(children && v !in pristinePositive)return false
                                    if(persistence && ((initial as? Int) !in 1..127))return false
                                } else if(persistence) {
                                    if(!loaded(p))return false
                                } else if(children || !step(p,"split",stack))return false
                                locals.add(v)
                                ownedVars.add(v)
                            }
                            is ExpressionStatementTree -> {
                                val p=TreePath(sp,statement.expression)
                                if(persistence) {
                                    val nbtType=names.getValue("tag")
                                    val (t,q)=selector(p,"put","compound",listOf(stringType,nbtType),nbtType)?:return false
                                    val owner=tr.getElement(q) as? VariableElement?:return false
                                    val key=constantKey(t.arguments[0])?:return false
                                    if(q.leaf !is IdentifierTree || !literalKey(t.arguments[0]) || !approvedRefs.add(q.leaf) ||
                                        containers[owner]?.add(key)!=true || !saved(TreePath(p,t.arguments[1])))return false
                                } else if(children) {
                                    val (t,q)=selector(p,"putInt","compound",listOf(stringType,"int"),"void")?:return false
                                    if(!literalKey(t.arguments[0]) || !(ownedChild(q) || ownedRoot(q)) ||
                                        tr.getTypeMirror(TreePath(p,t.arguments[1]))?.kind!=TypeKind.INT)return false
                                } else if(!step(p,"grow","void") && !step(p,"shrink","void"))return false
                            }
                            is ReturnTree -> {
                                if(index!=block.statements.lastIndex)return false
                                val p=TreePath(sp,statement.expression?:return false)
                                if(children) {
                                    val (t,q)=selector(p,"getInt","compound",listOf(stringType),"int")?:return false
                                    if(!literalKey(t.arguments.single()) || !ownedChild(q))return false
                                } else if(!appendExpr(p)) {
                                    val (_,q)=selector(p,"isEmpty","stack",emptyList(),"boolean")?:return false
                                    if(!known(q))return false
                                }
                            }
                            else -> return false
                        }
                    }
                    return block.statements.lastOrNull() is ReturnTree
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(t.isStatic && (n.startsWith(names.getValue("stack")+".") || n.startsWith(names.getValue("items")+"."))) {
                            blocked=true; hits.add(mark(t))
                        }
                        if(old && !t.isStatic && n in names.filterKeys { it in replacements }.values) {
                            val r=span(t)
                            if(r==null || !source.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else edits.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        if(marker(currentPath)) {
                            val member=generateSequence(currentPath) { it.parentPath }.firstOrNull { it.leaf is MethodTree }
                            if(member==null || (checkedMethods.add(member.leaf) && !method(member))) {
                                blocked=true
                                hits.add(mark(t))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {scanned.add(currentPath);super.visitIdentifier(t,x)}
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {scanned.add(currentPath);super.visitMemberSelect(t,x)}
                }.scan(u,Unit)
                val editedTypes=names.filterKeys { it in replacements }.keys.map { native.getValue(it) }
                for(p in scanned) {
                    val resolved=tr.getElement(p)
                    if((resolved in editedTypes && p.leaf !in supported) ||
                        (resolved in ownedVars && p.leaf !in approvedRefs)) {
                        blocked=true; hits.add(mark(p.leaf))
                    }
                }
                Checked(source,if(hits.isEmpty())emptyList() else edits,hits,signatures,blocked)
            }
            return result to diagnostics.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
        }
    }

    private fun cohort(root: Path): List<Snapshot> {
        require(root.toRealPath() == root)
        val src = root.resolve("src")
        val java = src.resolve("main/java")
        if (!Files.exists(src, NOFOLLOW_LINKS)) return emptyList()
        require(src.toRealPath() == src)
        var bytes = 0L
        return Files.walk(src).use { p ->
            p.sorted().filter { !it.startsWith(src.resolve("test")) }.map { f ->
                require(!Files.isSymbolicLink(f)) { "Redirected production stack-transfer source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production stack-transfer source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Stack-transfer cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==active) { "Expected selected owned stock stack profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (beforeChecks,oldValid)=check(before,old,true,execution)
            val hits=beforeChecks.flatMap { it.hits }
            fun held(message:String):PassResult {
                hits.forEach { it.refuse(message) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(message)))
            }
            if(hits.isEmpty())return PassResult(name,emptyList())
            if(!oldValid || beforeChecks.any { it.blocked })
                return held(if(stackability)"Item stackability requires the exact Forge predicate over fresh stock values and closed private primitive tags; borrowed capability stacks, null, aliases, or custom item/tag behavior are held" else if(handler)"ItemStackHandler requires exact fresh instances, bounded literal slots, fresh positive stock stacks and a private native unescaped snapshot; borrowed tags, wrappers and subclass callbacks are held" else if(persistence)"Keyed save/load requires owned positive stock, exact native codec and an owned untouched key carrying its saved data" else if(children)"Child-tag migration requires a positive stock stack, fixed keys and nonescaping child aliases"
                    else "Stock stack transfer requires fresh declared stock stacks with closed mutation and scalar observation; split requires an unmodified strictly positive literal source")
            val after=beforeChecks.map { r ->
                val edits=r.edits.distinct().sortedBy { it.a }
                require(edits.zipWithNext().all { (x,y) -> x.b<=y.a && x.a<y.a }) { "Overlapping position NBT edits" }
                r.source.copy(text=edits.asReversed().fold(r.source.text) { t,e -> t.replaceRange(e.a,e.b,e.value) })
            }
            val (targetResults,newValid)=check(after,new,false,RuleExecution())
            if(!newValid || targetResults.any { it.blocked } || targetResults.map { it.signatures }!=beforeChecks.map { it.signatures })
                return held("Stock stack transfer output failed exact target ownership or native signature replay")
            val plans=before.zip(after).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Stock stack transfer proof input drift"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            beforeChecks.filter { it.source.file in io.written }.flatMap { it.hits }.forEach { it.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(stackability)"Preserve the exact Forge native strict or relaxed stacking predicate, including tag and capability comparison" else if(handler)"Move a closed native ItemStackHandler snapshot without changing slot identity, size or save format" else if(persistence)"Preserve stock stack native keyed save/load" else if(children)"Preserve stock stack child tag identity and owned fields"
                    else "Preserve stock stack transfer, source mutation and count observations",it.before,it.after,Confidence.HIGH,active)
            },errors=io.errors))
        } catch(e:Exception) { PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed position NBT proof failed")) }
    }

    companion object {
        const val profile="forge-native-java-owned-stock-stack-transfer-v1"
        const val childProfile="forge-native-java-owned-stock-child-tag-v1"
        private val stackingPredicates=setOf("canItemStacksStack","canItemStacksStackRelaxed")
        const val stackabilityProfile="forge-native-java-owned-stock-stackability-v1"
        const val handlerProfile="forge-native-java-owned-stock-item-handler-v1"
        const val persistProfile="forge-native-java-owned-stock-keyed-save-v1"
    }
}
