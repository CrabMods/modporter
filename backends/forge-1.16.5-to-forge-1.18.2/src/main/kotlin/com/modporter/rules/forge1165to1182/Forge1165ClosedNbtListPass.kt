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

/** Rebind fresh homogeneous lists of native compounds without broad List or tag escape. */
internal class Forge1165ClosedNbtListPass(private val marker:Path, private val doubleList:Boolean=false):Pass {
    private val rule=if(doubleList) doubleProfile else profile
    override val name=if(doubleList) "Forge typed closed native double NBT list" else "Forge typed closed native compound NBT list"
    override val order=99
    override val registeredRuleIds=setOf(rule)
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
            val listName=if(old)"net.minecraft.nbt.ListNBT" else targetList
            val compName=if(old)"net.minecraft.nbt.CompoundNBT" else targetCompound
            val tagName=if(old)"net.minecraft.nbt.INBT" else "net.minecraft.nbt.Tag"
            val list=requireNotNull(task.elements.getTypeElement(listName))
            val compound=requireNotNull(task.elements.getTypeElement(compName))
            val tag=requireNotNull(task.elements.getTypeElement(tagName))
            val doubleName=if(old)"net.minecraft.nbt.DoubleNBT" else targetDouble
            val doubleTag=if(doubleList)requireNotNull(task.elements.getTypeElement(doubleName))else null
            val abstractList=requireNotNull(task.elements.getTypeElement("java.util.AbstractList"))
            val nominal=setOfNotNull(list,compound,tag,doubleTag)
            require(nominal.all { tr.getPath(it)==null } && tr.getPath(abstractList)==null &&
                task.types.isSubtype(compound.asType(),tag.asType()) &&
                (doubleTag==null || task.types.isSubtype(doubleTag.asType(),tag.asType()) &&
                    doubleTag.enclosedElements.filterIsInstance<ExecutableElement>().filter { it.kind==ElementKind.CONSTRUCTOR }
                        .let { it.isNotEmpty() && it.all { c -> Modifier.PRIVATE in c.modifiers } }) &&
                task.types.isAssignable(task.types.erasure(list.asType()),task.types.erasure(abstractList.asType()))) { "Stock NBT list or exact private constructors do not match the pinned catalogue" }
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Local(val variable:VariableElement,val method:MethodTree,val ordinal:Int,val isList:Boolean)
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val locals=linkedMapOf<VariableElement,Local>()
                val used=linkedSetOf<VariableElement>()
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(rule,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(start:TreePath):MethodTree? {
                    var at:TreePath?=start
                    while(at!=null) {
                        when(val t=at.leaf){
                            is MethodTree -> return t
                            is LambdaExpressionTree,is ClassTree -> return null
                        }
                        at=at.parentPath
                    }
                    return null
                }
                fun editType(p:TreePath,type:TypeElement,to:String):Edit? {
                    val r=span(p.leaf) ?:return null
                    if(tr.getElement(p)!=type || f.text.substring(r) !in setOf(type.qualifiedName.toString(),type.simpleName.toString()))return null
                    return Edit(r.first,r.last+1,to)
                }
                fun freshCtor(p:TreePath,type:TypeElement,to:String):Pair<Tree,Edit>? {
                    val c=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    if(e.kind!=ElementKind.CONSTRUCTOR || e.enclosingElement!=type || Modifier.PUBLIC !in e.modifiers ||
                        e.parameters.isNotEmpty() || c.arguments.isNotEmpty() || c.classBody!=null ||
                        c.enclosingExpression!=null || c.typeArguments.isNotEmpty())return null
                    val edit=editType(TreePath(p,c.identifier),type,to) ?:return null
                    return c.identifier to edit
                }
                fun isType(t:javax.lang.model.type.TypeMirror?,e:TypeElement)=t!=null && task.types.isSameType(t,e.asType())
                fun nativeInstance(e:ExecutableElement?,declaration:TypeElement):Boolean =
                    e!=null && e.enclosingElement==declaration && e.kind==ElementKind.METHOD &&
                        Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers && !e.isVarArgs &&
                        e.typeParameters.isEmpty() && tr.getPath(e)==null
                fun intOperand(p:TreePath,t:ExpressionTree)=tr.getTypeMirror(TreePath(p,t))?.kind==TypeKind.INT
                fun scalar(p:TreePath,e:ExecutableElement?,t:MethodInvocationTree):String? {
                    if(!nativeInstance(e,compound) || e==null || t.typeArguments.isNotEmpty() ||
                        t.arguments.size!=e.parameters.size || e.parameters.firstOrNull()?.asType()?.toString()!="java.lang.String")return null
                    val key=(t.arguments.firstOrNull() as? LiteralTree)?.value as? String ?:return null
                    // Bound both DataOutput UTF-16 code units and bytes without changing the key.
                    if(key.sumOf { c:Char -> if(c.code in 1..127)1L else if(c.code<=2047)2L else 3L }>65535L)return null
                    return when {
                        e.simpleName.contentEquals("getInt") && t.arguments.size==1 && e.returnType.kind==TypeKind.INT -> "getInt"
                        e.simpleName.contentEquals("putInt") && t.arguments.size==2 && e.returnType.kind==TypeKind.VOID &&
                            e.parameters[1].asType().kind==TypeKind.INT && intOperand(p,t.arguments[1]) -> "putInt"
                        else -> null
                    }
                }
                fun doubleFactory(p:TreePath):Pair<Tree,Edit>? {
                    val owner=doubleTag ?:return null
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val select=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,select)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(e.enclosingElement!=owner || e.kind!=ElementKind.METHOD ||
                        !e.simpleName.contentEquals("valueOf") ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
                        !isType(e.returnType,owner) || e.parameters.singleOrNull()?.asType()?.kind!=TypeKind.DOUBLE ||
                        t.arguments.size!=1 || t.typeArguments.isNotEmpty() ||
                        tr.getTypeMirror(TreePath(p,t.arguments.single()))?.kind!=TypeKind.DOUBLE)return null
                    val eType=editType(TreePath(sp,select.expression),owner,targetDouble) ?:return null
                    return select.expression to eType
                }
                fun readAttached(p:TreePath):Local? {
                    if(doubleList)return null
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    if(!s.identifier.contentEquals("getCompound") || s.expression !is IdentifierTree || t.typeArguments.isNotEmpty() ||
                        t.arguments.size!=1 || !intOperand(p,t.arguments.single()))return null
                    val sp=TreePath(p,s)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(!nativeInstance(e,list)||e.parameters.singleOrNull()?.asType()?.kind!=TypeKind.INT ||
                        !isType(e.returnType,compound))return null
                    val receiver=tr.getElement(TreePath(sp,s.expression))
                    return locals[receiver]?.takeIf { it.isList && method(p)===it.method }
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        val p=currentPath
                        val e=tr.getElement(p) as? VariableElement
                        if(e!=null && (isType(e.asType(),list)||isType(e.asType(),compound))) {
                            val isList=isType(e.asType(),list)
                            val type=if(isList)list else compound
                            val dest=if(isList)targetList else targetCompound
                            val m=method(p)
                            val decl=t.type?.let { editType(TreePath(p,it),type,dest) }
                            val fresh=t.initializer?.let { freshCtor(TreePath(p,it),type,dest) }
                            if(e.kind==ElementKind.LOCAL_VARIABLE && (!doubleList || isList) && m!=null && decl!=null && fresh!=null) {
                                val local=Local(e,m,locals.size,isList)
                                locals[e]=local
                                allowed.add(t.type);allowed.add(fresh.first)
                                hits.add(Hit(mark(t),"local:${local.ordinal}:$isList",if(old)listOf(decl,fresh.second)else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && n in setOfNotNull(listName,compName,doubleTag?.qualifiedName?.toString())) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && nominal.any { n.startsWith(it.qualifiedName.toString()+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val rp=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val recv=locals[tr.getElement(rp)]
                            val fromLookup=readAttached(rp)
                            val typedLookup=readAttached(p)
                            val acceptedDoubleChild = doubleList && doubleFactory(p)?.first in allowed
                            if(!acceptedDoubleChild && (recv!=null || fromLookup!=null || e?.enclosingElement in nominal ||
                                isType(tr.getTypeMirror(rp),list)||isType(tr.getTypeMirror(rp),compound))) {
                                var success=false
                                if(typedLookup!=null) {
                                    val up=p.parentPath
                                    val outer=up?.leaf as? MemberSelectTree
                                    val call=up?.parentPath?.leaf as? MethodInvocationTree
                                    val op=if(outer?.expression===t && call?.methodSelect===outer)
                                        scalar(requireNotNull(up.parentPath),tr.getElement(up) as? ExecutableElement,call) else null
                                    if(op!=null) {
                                        allowed.add(s.expression);used.add(typedLookup.variable)
                                        hits.add(Hit(mark(t),"index:${typedLookup.ordinal}:$op",emptyList()))
                                        success=true
                                    }
                                } else if(fromLookup!=null) {
                                    // The nested lookup records the span and checks the exact terminal binding.
                                    success=scalar(p,e,t)!=null
                                } else if(recv!=null && s.expression is IdentifierTree && method(p)===recv.method && t.typeArguments.isEmpty()) {
                                    var shape:String?=null
                                    var changes=emptyList<Edit>()
                                    if(doubleList && recv.isList && nativeInstance(e,list) && e!=null &&
                                        s.identifier.contentEquals("getDouble") && e.returnType.kind==TypeKind.DOUBLE &&
                                        e.parameters.singleOrNull()?.asType()?.kind==TypeKind.INT && t.arguments.size==1 &&
                                        intOperand(p,t.arguments.single())) shape="get-double"
                                    if(recv.isList && nativeInstance(e,list) && e!=null && e.parameters.isEmpty() && t.arguments.isEmpty()) {
                                        if(s.identifier.contentEquals("size") && e.returnType.kind==TypeKind.INT)shape="size"
                                        if(!doubleList && s.identifier.toString() in elementTypes && e.returnType.kind==TypeKind.BYTE) {
                                            val r=span(s)
                                            val before=s.identifier.toString()
                                            if(r!=null && f.text.substring(r).endsWith("."+before) && (old || before=="getElementType")) {
                                                if(old && before!="getElementType")changes=listOf(Edit(r.last+1-before.length,r.last+1,"getElementType"))
                                                shape="element-type"
                                            }
                                        }
                                    }
                                    if(recv.isList && s.identifier.contentEquals("add") && nativeInstance(e,abstractList) &&
                                        e!=null && t.arguments.size==1 && e.returnType.kind==TypeKind.BOOLEAN &&
                                        (p.parentPath?.leaf as? ExpressionStatementTree)?.expression===t) {
                                        val effective=task.types.asMemberOf(list.asType() as javax.lang.model.type.DeclaredType,e)
                                            as? javax.lang.model.type.ExecutableType
                                        if(isType(effective?.parameterTypes?.singleOrNull(),tag)) {
                                            val arg=t.arguments.single()
                                            val ap=TreePath(p,arg)
                                            val local=locals[tr.getElement(ap)]
                                            val fresh=freshCtor(ap,compound,targetCompound)
                                            val d=if(doubleList)doubleFactory(ap)else null
                                            if(d!=null) {
                                                allowed.add(d.first)
                                                if(old)changes=listOf(d.second)
                                                shape="append:double"
                                            } else if(!doubleList && local!=null && !local.isList && arg is IdentifierTree && local.method===recv.method) {
                                                allowed.add(arg);used.add(local.variable)
                                                shape="append:${local.ordinal}"
                                            } else if(!doubleList && fresh!=null) {
                                                allowed.add(fresh.first)
                                                if(old)changes=listOf(fresh.second)
                                                shape="append:fresh"
                                            }
                                        }
                                    }
                                    if(!doubleList && !recv.isList)shape=scalar(p,e,t)
                                    if(shape!=null) {
                                        allowed.add(s.expression);used.add(recv.variable)
                                        hits.add(Hit(mark(t),"use:${recv.ordinal}:$shape",changes));success=true
                                    }
                                }
                                if(!success)hits.add(Hit(mark(t),null,emptyList()))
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
                if(locals.keys.any { it !in used })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in nominal || e in locals || e is VariableElement && e.enclosingElement in nominal) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOfNotNull(listName,compName,tagName,doubleTag?.qualifiedName?.toString()) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production closed-nbt-compound-list source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production closed-nbt-compound-list source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Closed-compound-list cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==rule) { "Expected closed-nbt-compound-list profile and two independently pinned stock SDKs" }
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
                return held(if(doubleList) "Double lists require fresh local native ownership, exact ordered double-only append and native scalar reads"
                    else "Compound lists require fresh closed native list and compound values, ordered compound-only append, and immediate indexed scalar reads or writes")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping closed-nbt-compound-list source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted owned list operation did not bind to the same native typed traversal")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Closed-compound-list proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(doubleList) "Rebind owned homogeneous double NBT list and preserve ordered unboxed observations"
                    else "Rebind closed homogeneous compound NBT lists without changing ordering or references",it.before,it.after,Confidence.HIGH,rule)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed closed-nbt-compound-list proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-closed-nbt-compound-list-v1"
        const val doubleProfile="forge-native-java-closed-nbt-double-list-v1"
        private const val targetDouble="net.minecraft.nbt.DoubleTag"
        private const val targetList="net.minecraft.nbt.ListTag"
        private const val targetCompound="net.minecraft.nbt.CompoundTag"
        private val elementTypes=setOf("getTagType","getElementType")
    }
}
