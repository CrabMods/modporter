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

/** Rebind a known native equipment slot index, never the independent filter flag. */
internal class Forge1165EquipmentIndexPass(private val marker:Path, private val slotMask:Boolean=false):Pass {
    private val selector=if(slotMask)maskProfile else profile
    override val name=if(slotMask)"Forge typed fixed-width equipment slot config mask" else "Forge typed equipment slot index"
    override val order=99
    override val registeredRuleIds=setOf(selector)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val start:Int,val end:Int,val replacement:String)
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)

    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            require(native.kind==ElementKind.ENUM && tr.getPath(native)==null)
            if(slotMask)require(native.enclosedElements.filter { it.kind==ElementKind.ENUM_CONSTANT }
                .map { it.simpleName.toString() }==listOf("MAINHAND","OFFHAND","FEET","LEGS","CHEST","HEAD"))
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(selector,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                // A final private initialized array has an immutable length even when its elements are subsequently updated.
                fun observed(p:TreePath,slotIndex:Int):Boolean {
                    var current=p
                    while(current.parentPath?.leaf is ParenthesizedTree)current=current.parentPath
                    val parent=current.parentPath?:return false
                    if(parent.leaf is ReturnTree)return true
                    val access=parent.leaf as? ArrayAccessTree ?:return false
                    if(access.index!==current.leaf)return false
                    val ap=TreePath(parent,access.expression)
                    val array=when(val e=tr.getElement(ap)) {
                        is VariableElement -> {
                            if(e.kind!=ElementKind.FIELD || e.modifiers!=setOf(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))return false
                            val decl=tr.getPath(e)?:return false
                            val host=decl.parentPath?.leaf as? ClassTree ?:return false
                            val ownerClass=e.enclosingElement as? TypeElement ?:return false
                            // No superclass/default interface or earlier class initializer can call before assignment.
                            if(decl.compilationUnit!==u || host.kind!=Tree.Kind.CLASS ||
                                host.extendsClause!=null || host.implementsClause.isNotEmpty() ||
                                host.members.takeWhile { it!==decl.leaf }.any {
                                    it is BlockTree && it.isStatic || it is VariableTree &&
                                        Modifier.STATIC in it.modifiers.flags && it.initializer!=null
                                } || (access.expression !is IdentifierTree &&
                                    (access.expression as? MemberSelectTree)?.let {
                                        tr.getElement(TreePath(ap,it.expression))
                                    }!=ownerClass))return false
                            (decl.leaf as? VariableTree)?.initializer as? NewArrayTree
                        }
                        else -> access.expression as? NewArrayTree
                    } ?:return false
                    return array.initializers?.let { slotIndex in it.indices && it.all { item -> item is LiteralTree } }==true
                }
                fun local(p:TreePath):Pair<VariableElement,TreePath>? {
                    if(p.leaf !is IdentifierTree)return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    if(e.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in e.modifiers)return null
                    val q=tr.getPath(e) ?:return null
                    if(q.compilationUnit!=u)return null
                    return e to q
                }
                fun directEdit(p:TreePath):Edit? {
                    val r=span(p.leaf) ?:return null
                    if(tr.getElement(p)!=native || f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,targetType)
                }
                data class Call(val member:ExecutableElement,val invocation:MethodInvocationTree,val receiver:TreePath)
                fun typedCall(p:TreePath):Call? {
                    val call=p.leaf as? MethodInvocationTree ?:return null
                    val member=call.methodSelect as? MemberSelectTree ?:return null
                    val sel=TreePath(p,member)
                    val e=tr.getElement(sel) as? ExecutableElement ?:return null
                    if(tr.getPath(e)!=null || e.parameters.size!=call.arguments.size || call.typeArguments.isNotEmpty())return null
                    return Call(e,call,TreePath(sel,member.expression))
                }
                fun orderedValues(p:TreePath):TreePath? {
                    val c=typedCall(p) ?:return null
                    val ret=c.member.returnType as? javax.lang.model.type.ArrayType ?:return null
                    if(c.member.enclosingElement!=native || !c.member.simpleName.contentEquals("values") ||
                        !c.member.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
                        c.member.parameters.isNotEmpty() || !task.types.isSameType(ret.componentType,native.asType()))return null
                    return c.receiver.takeIf { directEdit(it)!=null }
                }
                fun sole(p:TreePath):TreePath? {
                    val item=p.leaf
                    if(item !is BlockTree)return p
                    return item.statements.singleOrNull()?.let { TreePath(p,it) }
                }
                fun unparen(p:TreePath):TreePath {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    return q
                }
                data class Mask(val nodes:List<Tree>,val edits:List<Edit>,val flags:VariableElement,val set:VariableElement,val shape:String)
                val masks=mutableListOf<Mask>()
                fun matchMask(p:TreePath,t:ForLoopTree):Mask? {
                    val iv=t.initializer.singleOrNull() as? VariableTree ?:return null
                    val ip=TreePath(p,iv)
                    val i=tr.getElement(ip) as? VariableElement ?:return null
                    if(i.asType().kind!=TypeKind.INT || (iv.initializer as? LiteralTree)?.value!=0)return null
                    val cond=t.condition as? BinaryTree ?:return null
                    val cp=TreePath(p,cond)
                    if(cond.kind!=Tree.Kind.LESS_THAN || tr.getElement(TreePath(cp,cond.leftOperand))!=i)return null
                    val len=cond.rightOperand as? MemberSelectTree ?:return null
                    if(!len.identifier.contentEquals("length"))return null
                    val values=orderedValues(TreePath(TreePath(cp,len),len.expression)) ?:return null
                    val update=t.update.singleOrNull() ?:return null
                    val inc=update.expression as? UnaryTree ?:return null
                    if(inc.kind !in setOf(Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.PREFIX_INCREMENT) ||
                        tr.getElement(TreePath(TreePath(TreePath(p,update),inc),inc.expression))!=i)return null
                    val b=sole(TreePath(p,t.statement)) ?:return null
                    val iff=b.leaf as? IfTree ?:return null
                    if(iff.elseStatement!=null)return null
                    val condition=unparen(TreePath(b,iff.condition))
                    val parse=typedCall(condition) ?:return null
                    val jb=task.elements.getTypeElement("java.lang.Boolean")
                    if(parse.member.enclosingElement!=jb || tr.getElement(parse.receiver)!=jb ||
                        !parse.member.simpleName.contentEquals("parseBoolean") || parse.member.returnType.kind!=TypeKind.BOOLEAN ||
                        Modifier.STATIC !in parse.member.modifiers || parse.member.parameters.singleOrNull()?.asType()?.toString()!="java.lang.String")return null
                    val access=parse.invocation.arguments.singleOrNull() as? ArrayAccessTree ?:return null
                    val ap=TreePath(condition,access)
                    val flagRef=TreePath(ap,access.expression)
                    val (flags,flagDecl)=local(flagRef) ?:return null
                    if(flags.asType().toString()!="java.lang.String[]")return null
                    val arr=(flagDecl.leaf as? VariableTree)?.initializer as? NewArrayTree ?:return null
                    val elems=arr.initializers ?:return null
                    if(elems.size !in 6..70 || elems.any { it !is LiteralTree || it.value!=null && it.value !is String })return null
                    val ix=TreePath(ap,access.index)
                    val offset=if(tr.getElement(ix)==i)0 else {
                        val plus=ix.leaf as? BinaryTree ?:return null
                        if(plus.kind!=Tree.Kind.PLUS || tr.getElement(TreePath(ix,plus.leftOperand))!=i)return null
                        ((plus.rightOperand as? LiteralTree)?.value as? Int)?.takeIf { it in 0..64 } ?:return null
                    }
                    if(elems.size<offset+6)return null
                    val yes=sole(TreePath(b,iff.thenStatement)) ?:return null
                    val statement=yes.leaf as? ExpressionStatementTree ?:return null
                    val addPath=TreePath(yes,statement.expression)
                    val add=typedCall(addPath) ?:return null
                    val enums=task.elements.getTypeElement("java.util.EnumSet")
                    val abstract=task.elements.getTypeElement("java.util.AbstractCollection")
                    val setBase=task.elements.getTypeElement("java.util.Set")
                    if(add.member.enclosingElement !in setOf(enums,abstract,setBase) ||
                        !add.member.simpleName.contentEquals("add") || add.member.returnType.kind!=TypeKind.BOOLEAN ||
                        add.member.parameters.size!=1 || Modifier.STATIC in add.member.modifiers)return null
                    val (set,sd)=local(add.receiver) ?:return null
                    val decl=sd.leaf as? VariableTree ?:return null
                    val param=decl.type as? ParameterizedTypeTree ?:return null
                    val pt=TreePath(sd,param)
                    val ct=TreePath(pt,param.typeArguments.singleOrNull() ?:return null)
                    val st=set.asType() as? javax.lang.model.type.DeclaredType ?:return null
                    if(st.asElement()!=enums || st.typeArguments.size!=1 || !task.types.isSameType(st.typeArguments.single(),native.asType()))return null
                    val initPath=TreePath(sd,decl.initializer ?:return null)
                    val init=typedCall(initPath) ?:return null
                    if(init.member.enclosingElement!=enums || tr.getElement(init.receiver)!=enums ||
                        !init.member.simpleName.contentEquals("noneOf") || Modifier.STATIC !in init.member.modifiers)return null
                    val literal=init.invocation.arguments.singleOrNull() as? MemberSelectTree ?:return null
                    if(!literal.identifier.contentEquals("class"))return null
                    val classOwner=TreePath(TreePath(initPath,literal),literal.expression)
                    val picked=add.invocation.arguments.singleOrNull() as? ArrayAccessTree ?:return null
                    val pp=TreePath(addPath,picked)
                    if(tr.getElement(TreePath(pp,picked.index))!=i)return null
                    val pickedOwner=orderedValues(TreePath(pp,picked.expression)) ?:return null
                    val ds=listOf(ct,classOwner,pickedOwner,values)
                    return Mask(ds.map { it.leaf }+listOf(flagRef.leaf,add.receiver.leaf),ds.map { directEdit(it) ?:return null },
                        flags,set,"mask:$offset:"+elems.size)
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
                        if(!t.isStatic && old && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList()));blocked=true }
                    }
                    override fun visitForLoop(t:ForLoopTree,x:Unit) {
                        if(slotMask)matchMask(currentPath,t)?.let { shape ->
                            if(masks.any { it.set==shape.set || it.flags==shape.flags }) blocked=true
                            masks.add(shape);allowed.addAll(shape.nodes)
                            hits.add(Hit(mark(t),shape.shape,if(old)shape.edits else emptyList()))
                        }
                        super.visitForLoop(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel)
                            val m=tr.getElement(sp) as? ExecutableElement
                            if(!slotMask && m?.enclosingElement==native && m.simpleName.contentEquals("getIndex")) {
                                val recv=sel.expression as? MemberSelectTree
                                val rp=recv?.let { TreePath(sp,it) }
                                val e=rp?.let { tr.getElement(it) as? VariableElement }
                                val q=if(recv!=null && rp!=null)TreePath(rp,recv.expression)else null
                                val r=q?.let { span(it.leaf) }
                                val actual=e?.simpleName?.toString()
                                val ix=positions[actual]
                                if(r!=null && e?.kind==ElementKind.ENUM_CONSTANT && e.enclosingElement==native &&
                                    tr.getElement(q)==native && f.text.substring(r) in setOf(owner,owner.substringAfterLast('.')) &&
                                    t.arguments.isEmpty() && t.typeArguments.isEmpty() && m.parameters.isEmpty() &&
                                    m.returnType.kind==TypeKind.INT && Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
                                    ix!=null && observed(p,ix)) {
                                    allowed.add(q.leaf);allowed.add(requireNotNull(recv))
                                    hits.add(Hit(mark(t),"index:"+actual,if(old)listOf(Edit(r.first,r.last+1,targetType))else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                if(slotMask)for(p in scanned) {
                    val e=tr.getElement(p)
                    val mask=masks.firstOrNull { it.flags==e || it.set==e } ?:continue
                    if(p.leaf in allowed)continue
                    val sel=p.parentPath?.leaf as? MemberSelectTree
                    val host=p.parentPath?.parentPath
                    val c=host?.let(::typedCall)
                    val method=c?.member?.simpleName?.toString()
                    val safe=mask.set==e && sel?.expression===p.leaf && c!=null && c.receiver.leaf===p.leaf &&
                        c.member.enclosingElement.toString() in setOf("java.util.EnumSet","java.util.Set","java.util.AbstractCollection") &&
                        method in setOf("size","isEmpty") && c.member.parameters.isEmpty() &&
                        c.member.returnType.kind in setOf(TypeKind.INT,TypeKind.BOOLEAN)
                    if(!safe) {blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))}
                }
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e?.kind==ElementKind.ENUM_CONSTANT && e.enclosingElement==native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(hint!=null) { blocked=true;hits.add(Hit(mark(hint),null,emptyList())) }
                }
                result[f.file]=Result(hits,imports,blocked)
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
                require(!Files.isSymbolicLink(f)) { "Redirected production equipment-index source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production equipment-index source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Equipment-index cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selector) { "Expected equipment-index profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held(if(slotMask) "Slot-mask migration requires a fixed-width literal String array, a bounded native six-slot loop, and a nonescaping EnumSet observed only by size or emptiness" else "Equipment index requires a known native enum constant and an observed scalar or statically bounded array access; open slots and filter flags are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping equipment-index source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted equipment slot did not rebind to the same native constant and scalar index")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Equipment-index proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(slotMask) "Preserve the native positional slot configuration and owned mask" else "Rebind the exact native equipment slot constant and its scalar index",it.before,it.after,Confidence.HIGH,selector)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed equipment-index proof failed"))
        }
    }

    companion object {
        const val maskProfile="forge-native-java-equipment-positional-config-mask-v1"
        const val profile="forge-native-java-equipment-index-v1"
        private const val oldType="net.minecraft.inventory.EquipmentSlotType"
        private const val targetType="net.minecraft.world.entity.EquipmentSlot"
        // Native slot-group indices, not ordinal, Inventory offset, or filter flag (on either side).
        private val positions=mapOf("MAINHAND" to 0,"OFFHAND" to 1,"FEET" to 0,"LEGS" to 1,"CHEST" to 2,"HEAD" to 3)
    }
}
