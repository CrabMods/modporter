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

/** Rebind a known native mutable position, never the independent filter flag. */
internal class Forge1165MutablePositionPass(private val marker:Path):Pass {
    override val name="Forge typed mutable position"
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

    private data class Local(val method: MethodTree, val ordinal: Int)
    private fun type(t:javax.lang.model.type.TypeMirror?):TypeElement? =
        (t as? javax.lang.model.type.DeclaredType)?.asElement() as? TypeElement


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
            val baseName=if(old)oldBase else targetBase
            val owner=if(old)oldType else targetType
            val getters=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val base=requireNotNull(task.elements.getTypeElement(baseName))
            val coordinate=requireNotNull(task.elements.getTypeElement(getters))
            require(native.kind==ElementKind.CLASS && native.enclosingElement==base &&
                type(native.superclass)==base && type(base.superclass)==coordinate &&
                listOf(native,base,coordinate).all { tr.getPath(it)==null })
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val locals=linkedMapOf<VariableElement,Local>()
                val mutated=linkedSetOf<VariableElement>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(p:TreePath):MethodTree? {
                    var candidate:TreePath?=p
                    while(candidate!=null) {
                        when(val t=candidate.leaf) {
                            is MethodTree -> return t
                            is LambdaExpressionTree,is ClassTree -> return null
                        }
                        candidate=candidate.parentPath
                    }
                    return null
                }
                fun nominal(p:TreePath):Pair<IntRange,Tree?>? {
                    val r=span(p.leaf)?:return null
                    val t=p.leaf
                    if(tr.getElement(p)!=native ||
                        f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.'),owner.substringAfterLast(baseName.substringBeforeLast('.')+".")))
                        return null
                    val parent=(t as? MemberSelectTree)?.expression
                    if(parent!=null && tr.getElement(TreePath(p,parent))!=base)return null
                    return r to parent
                }
                fun arguments(p:TreePath,args:List<ExpressionTree>,sizes:Set<Int>):Boolean =
                    args.size in sizes && args.all { tr.getTypeMirror(TreePath(p,it))?.kind==TypeKind.INT }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        val p=currentPath
                        val e=tr.getElement(p) as? VariableElement
                        if(type(e?.asType())==native) {
                            val m=method(p)
                            val c=t.initializer as? NewClassTree
                            val cp=c?.let { TreePath(p,it) }
                            val call=cp?.let { tr.getElement(it) as? ExecutableElement }
                            val decl=t.type?.let { TreePath(p,it) }
                            val construct=if(cp!=null && c!=null)TreePath(cp,c.identifier)else null
                            val x1=decl?.let(::nominal)
                            val x2=construct?.let(::nominal)
                            if(e!=null && e.kind==ElementKind.LOCAL_VARIABLE && m!=null && c!=null && cp!=null &&
                                call?.enclosingElement==native && call.kind==ElementKind.CONSTRUCTOR &&
                                Modifier.PUBLIC in call.modifiers && call.parameters.all { it.asType().kind==TypeKind.INT } &&
                                arguments(cp,c.arguments,setOf(0,3)) && call.parameters.size==c.arguments.size &&
                                c.classBody==null && c.enclosingExpression==null && c.typeArguments.isEmpty() &&
                                x1!=null && x2!=null && decl!=null && construct!=null) {
                                val local=Local(m,locals.size)
                                locals[e]=local
                                allowed.add(decl.leaf);allowed.add(construct.leaf)
                                listOfNotNull(x1.second,x2.second).forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),"local:${local.ordinal}:${c.arguments.size}",if(old) listOf(x1.first,x2.first).map {
                                    Edit(it.first,it.last+1,targetType)
                                } else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && n in setOf(owner,baseName)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && (n.startsWith(owner+".") || n.startsWith(baseName+"."))) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val rp=TreePath(sp,s.expression)
                            val recv=tr.getElement(rp) as? VariableElement
                            val local=locals[recv]
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(type(tr.getTypeMirror(rp))==native || local!=null) {
                                val methodName=s.identifier.toString()
                                val at=span(s)?.last?.plus(1)
                                val from=at?.minus(methodName.length)
                                val realToken=from!=null && at!=null && from>=0 && f.text.substring(from,at)==methodName
                                val params=e?.parameters ?: emptyList()
                                val common=local!=null && s.expression is IdentifierTree &&
                                    method(p)===local.method && e!=null && Modifier.PUBLIC in e.modifiers &&
                                    Modifier.STATIC !in e.modifiers && t.typeArguments.isEmpty()
                                val stmt=p.parentPath?.leaf as? ExpressionStatementTree
                                val acceptable=when {
                                    !common -> false
                                    methodName in setOf("setPos","set") -> stmt?.expression===t &&
                                        (old || methodName=="set") && e?.enclosingElement==native &&
                                        type(e.returnType)==native && params.size==3 &&
                                        params.all { it.asType().kind==TypeKind.INT } && arguments(p,t.arguments,setOf(3)) && realToken
                                    methodName in axes -> e?.enclosingElement==coordinate && e.returnType.kind==TypeKind.INT &&
                                        params.isEmpty() && t.arguments.isEmpty()
                                    else -> false
                                }
                                if(acceptable && local!=null && recv!=null) {
                                    allowed.add(s.expression)
                                    if(methodName !in axes)mutated.add(recv)
                                    hits.add(Hit(mark(t),"use:${local.ordinal}:${if(methodName in axes)methodName else "set"}",
                                        if(old && methodName=="setPos")listOf(Edit(requireNotNull(from),requireNotNull(at),"set"))
                                        else emptyList()))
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
                if(locals.keys.any { it !in mutated })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e==base || e in locals) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(owner,baseName) } ?:
                        scanned.firstOrNull { it.leaf.toString() in setOf(owner,baseName) }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production mutable-position source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production mutable-position source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Mutable-position cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected mutable-position profile and two independently pinned stock SDKs" }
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
                return held("Mutable positions require fresh nonescaping stock locals, standalone three-int updates, and native integer coordinate observations")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping mutable-position source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted mutable position did not rebind to the same stock local and native coordinate operations")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Mutable-position proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact stock local mutable coordinate construction, int writes and integer reads",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed mutable-position proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-mutable-position-v1"
        private const val oldBase="net.minecraft.util.math.BlockPos"
        private const val targetBase="net.minecraft.core.BlockPos"
        private const val oldType="$oldBase.Mutable"
        private const val targetType="$targetBase.MutableBlockPos"
        private val axes=setOf("getX","getY","getZ")
    }
}
