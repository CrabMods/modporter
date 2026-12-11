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
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Move stock ordered Direction plane iteration and non-null native rotations observed by name. */
internal class Forge1165DirectionPlanePass(private val marker:Path):Pass {
    override val name="Forge typed Direction plane"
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
    private fun qn(t:javax.lang.model.type.TypeMirror?):String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()




    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val d=DiagnosticCollector<JavaFileObject>()
        c.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=c.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val dir=task.elements.getTypeElement(owner)
            val plane=task.elements.getTypeElement(owner+".Plane")
            require(dir?.kind==ElementKind.ENUM && plane?.kind==ElementKind.ENUM && plane.enclosingElement==dir &&
                tr.getPath(dir)==null && tr.getPath(plane)==null)
            val result=linkedMapOf<Path,Result>()
            fun nativeConstant(e:javax.lang.model.element.Element?,host:TypeElement)=e is VariableElement &&
                e.kind==ElementKind.ENUM_CONSTANT && e.enclosingElement==host && tr.getPath(e)==null
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val references=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val loops=linkedMapOf<VariableElement,EnhancedForLoopTree>()
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun qualify(t:Tree,es:MutableList<Edit>):Boolean {
                    val r=span(t)?:return false
                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return false
                    types.add(t)
                    if(old)es.add(Edit(r.first,r.last+1,targetType))
                    return true
                }
                fun stringObservation(p:TreePath):Boolean {
                    val parent=p.parentPath ?:return false
                    val s=parent.leaf as? MemberSelectTree ?:return false
                    val call=parent.parentPath?.leaf as? MethodInvocationTree ?:return false
                    val m=tr.getElement(parent) as? ExecutableElement ?:return false
                    return s.expression===p.leaf && s.identifier.contentEquals("name") && call.methodSelect===s &&
                        call.arguments.isEmpty() && call.typeArguments.isEmpty() && m.parameters.isEmpty() &&
                        qn(m.returnType)=="java.lang.String" && 
                        (m.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.lang.Enum")==true &&
                        Modifier.FINAL in m.modifiers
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
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && v==owner && old) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList())); blocked=true }
                    }
                    override fun visitEnhancedForLoop(t:EnhancedForLoopTree,x:Unit) {
                        val p=currentPath
                        val vp=TreePath(p,t.variable)
                        val e=tr.getElement(vp) as? VariableElement
                        if(e!=null && e.kind==ElementKind.LOCAL_VARIABLE && qn(e.asType())==owner) {
                            val es=mutableListOf<Edit>()
                            val sel=t.expression as? MemberSelectTree
                            val qual=sel?.expression as? MemberSelectTree
                            val sp=sel?.let { TreePath(p,it) }
                            val qp=qual?.let { TreePath(requireNotNull(sp),it) }
                            if(qual!=null && qp!=null && sel.identifier.toString() in setOf("HORIZONTAL","VERTICAL") &&
                                nativeConstant(tr.getElement(sp),plane) && tr.getElement(qp)==plane &&
                                tr.getElement(TreePath(qp,qual.expression))==dir &&
                                tr.getElement(TreePath(vp,t.variable.type))==dir &&
                                qualify(qual.expression,es) && qualify(t.variable.type,es)) {
                                loops[e]=t
                                hits.add(Hit(mark(t),"plane:"+sel.identifier,es))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitEnhancedForLoop(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel)
                            val rp=TreePath(sp,sel.expression)
                            if(qn(tr.getTypeMirror(rp))==owner) {
                                val m=tr.getElement(sp) as? ExecutableElement
                                val e=tr.getElement(rp)
                                val vc=e as? VariableElement
                                val loop=vc?.let { loops[it] }
                                val constant=sel.expression as? MemberSelectTree
                                val cp=constant?.let { TreePath(rp,it.expression) }
                                val enum=constant!=null && cp!=null && nativeConstant(e,dir) && tr.getElement(cp)==dir
                                val edits=mutableListOf<Edit>()
                                val kind=when(m?.simpleName?.toString()) {
                                    "rotateY","getClockWise" -> "getClockWise"
                                    "rotateYCCW","getCounterClockWise" -> "getCounterClockWise"
                                    else -> null
                                }
                                val r=span(sel)
                                val from=r?.let { it.last+1-sel.identifier.length }
                                val admittedLoop=loop!=null && sel.expression.kind==Tree.Kind.IDENTIFIER
                                if(m!=null && m.enclosingElement==dir && kind!=null && qn(m.returnType)==owner &&
                                    Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers && m.parameters.isEmpty() &&
                                    t.arguments.isEmpty() && t.typeArguments.isEmpty() && stringObservation(p) && (admittedLoop || enum) &&
                                    r!=null && from!=null && from>=r.first && f.text.substring(from,r.last+1)==sel.identifier.toString() &&
                                    (!enum || qualify(requireNotNull(constant).expression,edits))) {
                                    references.add(sel.expression)
                                    if(old && kind!=sel.identifier.toString())edits.add(Edit(from,r.last+1,kind))
                                    hits.add(Hit(mark(t),kind+":"+(if(enum)constant!!.identifier else "loop"),edits))
                                } else if((admittedLoop || rp.leaf is MethodInvocationTree) && stringObservation(rp) && sel.identifier.contentEquals("name")) {
                                    references.add(sel.expression)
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
                    if((e==dir && p.leaf !in types) || (e in loops && p.leaf !in references)) {
                        blocked=true; hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && d.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val explicit=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner }
                    if(explicit!=null) {
                        blocked=true
                        hits.add(Hit(mark(explicit),null,emptyList()))
                    }
                }
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production direction-plane source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production direction-plane source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Legacy-format cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected direction-plane profile and two independently pinned stock SDKs" }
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
                return held("Direction requires native plane iteration or a non-null native enum observation without an escaping direction")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping direction-plane source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted direction did not rebind to the same stock plane or rotation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Legacy formatting proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind stock direction while preserving ordered plane traversal and exact rotation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed direction-plane proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-direction-plane-v1"
        private const val oldType="net.minecraft.util.Direction"
        private const val targetType="net.minecraft.core.Direction"
    }
}
