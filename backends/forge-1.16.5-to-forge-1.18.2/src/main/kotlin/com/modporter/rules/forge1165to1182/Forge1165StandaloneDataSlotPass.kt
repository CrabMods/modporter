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
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.ExpressionTree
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

/** Rebind standalone native integer slots; listener attachment belongs to a separate menu lifecycle proof. */

internal class Forge1165StandaloneDataSlotPass(private val marker:Path):Pass {
    override val name="Forge typed standalone data slot"
    override val order=99
    override val registeredRuleIds=setOf(profile)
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
            require(native.kind==ElementKind.CLASS && tr.getPath(native)==null)
            val legacy=old && native.enclosedElements.any { it.simpleName.contentEquals("single") }
            val factoryName=if(legacy)"single" else "standalone"
            val dirtyName=if(legacy)"isDirty" else "checkAndClearUpdateFlag"
            fun same(t:javax.lang.model.type.TypeMirror?):Boolean=t!=null && task.types.isSameType(t,native.asType())
            fun exact(t:TreePath):ExecutableElement?=(tr.getElement(t) as? ExecutableElement)?.takeIf {
                it.enclosingElement==native && Modifier.PUBLIC in it.modifiers &&
                    it.typeParameters.isEmpty() && !it.isVarArgs && tr.getPath(it)==null
            }
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val positions=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                data class Origin(val method:MethodTree?,val clazz:ClassTree?,val id:Int)
                val locals=linkedMapOf<VariableElement,Origin>()
                val used=mutableSetOf<Origin>()

                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=positions.getStartPosition(u,t);val b=positions.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun bind(t:Tree,from:String,to:String,edits:MutableList<Edit>):Boolean {
                    val r=span(t)?:return false
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return false
                    allowed.add(t)
                    if(old)edits.add(Edit(r.first,r.last+1,to))
                    return true
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(positions.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(p:TreePath):MethodTree? {
                    for(q in generateSequence(p){it.parentPath}) when(val t=q.leaf) {
                        is MethodTree -> return t
                        is LambdaExpressionTree,is ClassTree -> return null
                    }
                    return null
                }
                fun rename(t:MemberSelectTree,from:String,to:String,edits:MutableList<Edit>):Boolean {
                    if(!old || from==to)return true
                    val span=span(t)?:return false
                    if(!f.text.substring(span).endsWith(".$from"))return false
                    edits.add(Edit(span.last+1-from.length,span.last+1,to))
                    return true
                }
                fun fresh(path:TreePath,edits:MutableList<Edit>):Boolean {
                    val c=path.leaf as? MethodInvocationTree ?:return false
                    val sel=c.methodSelect as? MemberSelectTree ?:return false
                    val m=exact(path) ?:return false
                    val sp=TreePath(path,sel)
                    return c.arguments.isEmpty() && c.typeArguments.isEmpty() && m.parameters.isEmpty() &&
                        Modifier.STATIC in m.modifiers && m.simpleName.contentEquals(factoryName) && same(m.returnType) &&
                        tr.getElement(TreePath(sp,sel.expression))==native &&
                        bind(sel.expression,owner,targetType,edits) && rename(sel,factoryName,"standalone",edits)
                }
                fun clazz(p:TreePath):ClassTree? {
                    for(q in generateSequence(p){it.parentPath}) when(val t=q.leaf) {
                        is ClassTree -> return t
                        is LambdaExpressionTree -> return null
                    }
                    return null
                }
                fun directOwnedReceiver(t:ExpressionTree,p:TreePath,o:Origin):Boolean {
                    if(o.method!=null)return t is IdentifierTree && method(p)===o.method
                    return o.clazz!=null && clazz(p)===o.clazz && method(p)!=null &&
                        (t is IdentifierTree || t is MemberSelectTree &&
                            (t.expression as? IdentifierTree)?.name?.contentEquals("this")==true)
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
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(t.isStatic && n.startsWith("$owner.")) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        if(!t.isStatic && old && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        val p=currentPath
                        if(t.name.contentEquals("net"))blocked=true
                        val v=tr.getElement(p) as? VariableElement
                        if(same(v?.asType())) {
                            val method=method(p)
                            val clas=clazz(p)
                            val edits=mutableListOf<Edit>()
                            val owns=v!=null && (v.kind==ElementKind.LOCAL_VARIABLE && method!=null ||
                                v.kind==ElementKind.FIELD && clas!=null && Modifier.PRIVATE in v.modifiers &&
                                    Modifier.FINAL in v.modifiers && Modifier.STATIC !in v.modifiers)
                            if(!owns || v==null || t.initializer?.let { fresh(TreePath(p,it),edits) }!=true ||
                                !bind(t.type,owner,targetType,edits)) {
                                hits.add(Hit(mark(t),null,emptyList()))
                            } else {
                                val o=Origin(method,clas,locals.size)
                                locals[v]=o
                                hits.add(Hit(mark(t),"owned:${o.id}:${v.kind}",edits))
                            }
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val q=TreePath(TreePath(p,sel),sel.expression)
                            val recv=locals[tr.getElement(q)]
                            val actual=tr.getElement(p) as? ExecutableElement
                            // The initializer is checked once at its declaration; other allocations are refused by the owner-use scan.
                            if(recv!=null || actual?.enclosingElement==native && Modifier.STATIC !in actual.modifiers) {
                                val edits=mutableListOf<Edit>()
                                fun observe():String? {
                                    val m=exact(p)?:return null
                                    if(recv==null || !directOwnedReceiver(sel.expression,p,recv) || Modifier.STATIC in m.modifiers ||
                                        t.typeArguments.isNotEmpty() || t.arguments.size!=m.parameters.size)return null
                                    val src=m.simpleName.toString()
                                    val result=when(src) {
                                        "set" -> {
                                            if(m.parameters.singleOrNull()?.asType()?.kind!=TypeKind.INT ||
                                                tr.getTypeMirror(TreePath(p,t.arguments.single()))?.kind!=TypeKind.INT ||
                                                m.returnType.kind!=TypeKind.VOID || (p.parentPath?.leaf as? ExpressionStatementTree)?.expression!==t)
                                                return null
                                            "set"
                                        }
                                        "get" -> if(m.parameters.isEmpty() && m.returnType.kind==TypeKind.INT)"get" else return null
                                        dirtyName -> if(m.parameters.isEmpty() && m.returnType.kind==TypeKind.BOOLEAN &&
                                            rename(sel,dirtyName,"checkAndClearUpdateFlag",edits))"dirty" else return null
                                        else -> return null
                                    }
                                    allowed.add(sel.expression);used.add(recv)
                                    return "${recv.id}:$result"
                                }
                                val observed=observe()
                                hits.add(Hit(mark(t),observed,if(observed==null)emptyList() else edits))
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
                if(locals.values.any { it !in used })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in locals || e==native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production standalone-data-slot source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production standalone-data-slot source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Owned-vanilla-inventory cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected standalone-data-slot profile and two independently pinned stock SDKs" }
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
                return held("DataSlot migration requires standalone owned slots, exact scalar get/set/dirty operations, and no menu registration, aliases, or observer callbacks")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end<=x.start && x.start!=y.start }) { "Overlapping standalone data slot source edits" }
                file.copy(text=edits.fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } != b.getValue(p).hits.map { it.constant } })
                return held("Emitted DataSlot did not rebind to the same owned source slot and exact native get/set/dirty operations")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Owned-vanilla-inventory proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind an owned standalone native slot without changing full-width scalar state or dirty reset semantics",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed standalone-data-slot proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-standalone-data-slot-v1"
        private const val oldType="net.minecraft.util.IntReferenceHolder"
        private const val targetType="net.minecraft.world.inventory.DataSlot"
    }
}
