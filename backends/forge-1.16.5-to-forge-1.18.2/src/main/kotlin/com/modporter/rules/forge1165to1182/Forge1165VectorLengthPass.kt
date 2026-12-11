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

/** Rebind squared length of a fresh bounded native vector without allowing identity to escape. */
internal class Forge1165VectorLengthPass(private val marker:Path, private val dot:Boolean=false):Pass {
    private val selector=if(dot)dotProfile else profile
    private val previous=if(dot)"dotProduct" else "lengthSquared"
    private val current=if(dot)"dot" else "lengthSqr"
    override val name=if(dot)"Forge typed vector dot product" else "Forge typed vector squared length"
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
            val owner=if(old)oldType else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            require(native.kind==ElementKind.CLASS && tr.getPath(native)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val locals=linkedMapOf<VariableElement,Local>()
                val observed=linkedSetOf<VariableElement>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(selector,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(p:TreePath):MethodTree? {
                    var q:TreePath?=p
                    while(q!=null) {
                        when(val t=q.leaf) {
                            is MethodTree -> return t
                            is LambdaExpressionTree,is ClassTree -> return null
                        }
                        q=q.parentPath
                    }
                    return null
                }
                fun bounded(p:TreePath,depth:Int=0):Boolean {
                    if(depth>=32)return false
                    val kind=tr.getTypeMirror(p)?.kind ?:return false
                    if(kind in integral)return true
                    if(kind !in setOf(TypeKind.FLOAT,TypeKind.DOUBLE))return false
                    fun number(v:Any?):Boolean {
                        val n=(v as? Number)?.toDouble()?.let { kotlin.math.abs(it) } ?:return false
                        // Three squares remain finite and every nonzero square remains normal.
                        return n==0.0 || n in 1e-140..1e140
                    }
                    return when(val t=p.leaf) {
                        is LiteralTree -> number(t.value)
                        is IdentifierTree -> number((tr.getElement(p) as? VariableElement)?.constantValue)
                        is ParenthesizedTree -> bounded(TreePath(p,t.expression),depth+1)
                        is UnaryTree -> t.kind in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS) &&
                            bounded(TreePath(p,t.expression),depth+1)
                        is TypeCastTree ->
                            // A narrowing float cast of a bounded double may overflow or underflow; do not infer its result.
                            kind==TypeKind.DOUBLE && bounded(TreePath(p,t.expression),depth+1)
                        else -> false
                    }
                }
                fun nominal(p:TreePath):Edit? {
                    val r=span(p.leaf)?:return null
                    if(tr.getElement(p)!=native || f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,targetType)
                }
                fun constructor(p:TreePath):Pair<Tree,Edit>? {
                    val c=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    val edit=nominal(TreePath(p,c.identifier))?:return null
                    if(e.enclosingElement!=native || e.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers ||
                        e.parameters.map { it.asType().kind }!=listOf(TypeKind.DOUBLE,TypeKind.DOUBLE,TypeKind.DOUBLE) ||
                        c.arguments.size!=3 || c.arguments.any { !bounded(TreePath(p,it)) } ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty())return null
                    return c.identifier to edit
                }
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
                            val c=t.initializer?.let { constructor(TreePath(p,it)) }
                            val decl=t.type?.let { TreePath(p,it) }
                            val a=decl?.let(::nominal)
                            if(e!=null && e.kind==ElementKind.LOCAL_VARIABLE && m!=null && c!=null && a!=null) {
                                val local=Local(m,locals.size)
                                locals[e]=local
                                allowed.add(decl.leaf);allowed.add(c.first)
                                hits.add(Hit(mark(t),"local:${local.ordinal}",if(old)listOf(a,c.second)else emptyList()))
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
                        if(!t.isStatic && old && n==owner) {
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
                            var rp=TreePath(sp,s.expression)
                            while(rp.leaf is ParenthesizedTree)rp=TreePath(rp,(rp.leaf as ParenthesizedTree).expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val recv=tr.getElement(rp) as? VariableElement
                            val local=locals[recv]
                            if(e?.enclosingElement==native || type(tr.getTypeMirror(rp))==native || local!=null) {
                                val direct=constructor(rp)
                                val spelling=s.identifier.toString()
                                val end=span(s)?.last?.plus(1)
                                val start=end?.minus(spelling.length)
                                var second=t.arguments.singleOrNull()?.takeIf { dot }?.let { TreePath(p,it) }
                                while(second?.leaf is ParenthesizedTree)second=TreePath(second,(second.leaf as ParenthesizedTree).expression)
                                val rightDirect=second?.let(::constructor)
                                val rightVariable=second?.let { tr.getElement(it) as? VariableElement }
                                val rightLocal=locals[rightVariable]?.takeIf { second?.leaf is IdentifierTree && method(p)===it.method }
                                val signature=if(dot) e?.parameters?.singleOrNull()?.asType()?.let { task.types.isSameType(it,native.asType()) }==true &&
                                    second!=null && (rightDirect!=null || rightLocal!=null)
                                    else e?.parameters?.isEmpty()==true && t.arguments.isEmpty()
                                if(e?.enclosingElement==native && e.modifiers.contains(Modifier.PUBLIC) && Modifier.STATIC !in e.modifiers &&
                                    e.returnType.kind==TypeKind.DOUBLE && signature && t.typeArguments.isEmpty() &&
                                    (spelling==current || old && spelling==previous) &&
                                    start!=null && start>=0 && f.text.substring(start,end)==spelling &&
                                    (direct!=null || local!=null && rp.leaf is IdentifierTree && method(p)===local.method)) {
                                    direct?.let { allowed.add(it.first) }
                                    if(local!=null && recv!=null) { allowed.add(rp.leaf);observed.add(recv) }
                                    rightDirect?.let { allowed.add(it.first) }
                                    if(rightLocal!=null && rightVariable!=null && second!=null) { allowed.add(second.leaf);observed.add(rightVariable) }
                                    val rename=if(spelling==previous)Edit(start,end,current)else null
                                    val operation=if(dot)"dot:${local?.ordinal ?: "fresh"}:${rightLocal?.ordinal ?: "fresh"}"
                                        else "length:${local?.ordinal ?: "fresh"}"
                                    hits.add(Hit(mark(t),operation,if(old)listOfNotNull(direct?.second,rightDirect?.second,rename)else emptyList()))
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
                if(locals.keys.any { it !in observed })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e in locals || e is VariableElement && e.enclosingElement==native) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production vector-length source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production vector-length source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Vector-length cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selector) { "Expected vector-length profile and two independently pinned stock SDKs" }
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
                return held(if(dot) "Vector dot product requires two bounded fresh stock vectors with no nullable, open, overridden, or escaped owner"
                    else "Squared vector length requires a bounded fresh stock receiver and no vector escape; open, nullable, overridden, or chained vectors are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping vector-length source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held(if(dot) "Emitted vector dot product did not preserve its two exact stock operands"
                    else "Emitted vector length did not rebind to the same fresh stock vector and primitive squared length")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Vector-length proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(dot) "Rebind native dot product preserving left and right vector evaluation and native multiply-add order"
                    else "Rebind squared length of the same fresh stock vector without changing operand evaluation",it.before,it.after,Confidence.HIGH,selector)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed vector-length proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-vector-length-v1"
        const val dotProfile="forge-native-java-vector-dot-v1"
        private const val oldType="net.minecraft.util.math.vector.Vector3d"
        private const val targetType="net.minecraft.world.phys.Vec3"
        private val integral=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
    }
}
