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

/** Migrate exact primitive MathHelper epsilon comparisons without changing threshold, promotion or argument order. */

internal class Forge1165NativeEpsilonPass(private val marker:Path):Pass {
    override val name="Forge typed primitive epsilon comparison"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val start:Int,val end:Int,val replacement:String,val targetKind:TypeKind?=null)
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)



    private fun check(sources:List<Snapshot>,sdk:Path,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release","8"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=oldType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            require(native.kind==ElementKind.CLASS && tr.getPath(native)==null)
            val symbols=native.enclosedElements.filterIsInstance<ExecutableElement>().map { it.simpleName.toString() }
            val oldSelector=listOf("epsilonEquals","equal").single { it in symbols }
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
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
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
                        if(!t.isStatic && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val q=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(e?.enclosingElement==native || tr.getElement(q)==native) {
                                val selector=span(s)
                                val kind=e?.parameters?.map { it.asType().kind }?.takeIf { it.size==2 && it[0]==it[1] }?.firstOrNull()
                                val args=t.arguments.map { tr.getTypeMirror(TreePath(p,it))?.kind }
                                if(e?.enclosingElement==native && selector!=null && tr.getElement(q)==native &&
                                    f.text.substring(selector) in setOf("$owner.$oldSelector","MathHelper.$oldSelector") &&
                                    s.identifier.contentEquals(oldSelector) && e.simpleName.contentEquals(oldSelector) &&
                                    e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    kind in primitive && e.returnType.kind==TypeKind.BOOLEAN &&
                                    t.typeArguments.isEmpty() && args.size==2 && args.all { it in primitive }) {
                                    allowed.add(s.expression)
                                    hits.add(Hit(mark(t),"epsilon",listOf(Edit(selector.first,selector.last+1,targetSelector,kind))))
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
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e is VariableElement && e.enclosingElement==native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(hits.isEmpty() && diagnostics.diagnostics.any {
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

    private fun verifyTarget(sources:List<Snapshot>,sdk:Path,selectors:Map<Path,Map<Int,TypeKind>>):Boolean {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release","17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            if(diagnostics.diagnostics.any { it.kind==Diagnostic.Kind.ERROR }) return false
            val tr=Trees.instance(task)
            val native=requireNotNull(task.elements.getTypeElement("net.minecraft.util.Mth"))
            if(tr.getPath(native)!=null) return false
            val input=sources.associateBy { it.file.toUri() }
            if(units.map { it.sourceFile.toUri() }.toSet()!=input.keys) return false
            for(u in units) {
                val f=input.getValue(u.sourceFile.toUri())
                val expected=selectors.getValue(f.file)
                val bound=mutableSetOf<Int>()
                if(expected.isEmpty()) continue
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val at=tr.sourcePositions.getStartPosition(u,t.methodSelect).toInt()
                        if(at in expected) {
                            val path=currentPath
                            val s=t.methodSelect as? MemberSelectTree
                            val sp=TreePath(path,t.methodSelect)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val k = expected.getValue(at)
                            if(s!=null && tr.getElement(TreePath(sp,s.expression))==native &&
                                e?.enclosingElement==native && e.simpleName.contentEquals("equal") &&
                                e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                e.parameters.map { it.asType().kind }==listOf(k,k) &&
                                e.returnType.kind==TypeKind.BOOLEAN && t.arguments.size==2 &&
                                t.arguments.all { tr.getTypeMirror(TreePath(path,it))?.kind in primitive })
                                bound.add(at)
                        }
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                if(bound!=expected.keys) return false
            }
            return true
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
                require(!Files.isSymbolicLink(f)) { "Redirected production primitive-epsilon source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production primitive-epsilon source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Primitive-epsilon cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected primitive-epsilon profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Primitive epsilon requires the exact native float/double overload on primitive operands; mixed helpers, boxed operands and evaluated receivers are not moved")
            val positions=linkedMapOf<Path,Map<Int,TypeKind>>()
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedBy { it.start }
                require(edits.zipWithNext().all { (x,y) -> x.end<=y.start && x.start!=y.start }) { "Overlapping primitive epsilon source edits" }
                var offset=0
                val selectors=mutableMapOf<Int,TypeKind>()
                for(e in edits) {
                    if(e.targetKind!=null) selectors[e.start+offset]=e.targetKind
                    offset+=e.replacement.length-(e.end-e.start)
                }
                positions[file.file]=selectors
                file.copy(text=edits.asReversed().fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            if (!verifyTarget(output,new,positions))
                return held("Emitted primitive epsilon comparisons did not rebind to their exact native Mth overloads")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Primitive-epsilon proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Preserve native primitive epsilon thresholds and binding",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed primitive-epsilon proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-primitive-epsilon-v1"
        private const val oldType="net.minecraft.util.math.MathHelper"
        private val primitive=setOf(TypeKind.FLOAT,TypeKind.DOUBLE)
        private const val targetSelector="net.minecraft.util.Mth.equal"
    }
}
