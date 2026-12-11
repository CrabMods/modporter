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


/** Rebind stock six-double AABB size or immediate center coordinates without exposing box identities. */
internal class Forge1165OwnedAabbObservationPass(private val marker:Path):Pass {
    override val name="Forge typed native owned AABB observation"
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
    private data class Hit(val match:RuleExecution.Match,val owner:String?,val edits:List<Edit>)
    private data class Row(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private data class Result(val rows:Map<Path,Row>,val valid:Boolean)
    private fun inspect(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Result {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diag=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diag,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diag,listOf("-proc:none","--release",if(old)"8" else "17"),
                null,sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldOwner else targetOwner
            val vector=if(old)"net.minecraft.util.math.vector.Vector3d" else "net.minecraft.world.phys.Vec3"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val vec=requireNotNull(task.elements.getTypeElement(vector))
            require(tr.getPath(native)==null && tr.getPath(vec)==null)
            val legacy=old && native.enclosedElements.filterIsInstance<ExecutableElement>().any {
                it.simpleName.contentEquals("getAverageEdgeLength") && it.parameters.isEmpty() && it.returnType.kind==TypeKind.DOUBLE
            }
            val sizes=if(legacy)legacySizes else currentSizes
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(p:TreePath):TreePath {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    return q
                }
                fun exact(e:ExecutableElement?):Boolean =
                    e?.enclosingElement==native && tr.getPath(e)==null && Modifier.PUBLIC in e.modifiers &&
                        Modifier.STATIC !in e.modifiers && !e.isVarArgs && e.typeParameters.isEmpty()
                fun method(p:TreePath)=generateSequence(p){it.parentPath}.map{it.leaf}
                    .firstOrNull { it is MethodTree || it is LambdaExpressionTree || it is ClassTree } as? MethodTree
                fun typeEdit(t:Tree):Edit? {
                    val rng=span(t) ?:return null
                    if(f.text.substring(rng) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(rng.first,rng.last+1,targetOwner)
                }
                data class Known(val nodes:List<Tree>,val owner:VariableElement?,val edits:List<Edit>,val shape:String)
                fun fresh(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val n=p.leaf as? NewClassTree ?:return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    if(!exact(m) || m.kind!=ElementKind.CONSTRUCTOR || m.parameters.map{it.asType().kind}!=List(6){TypeKind.DOUBLE} ||
                        n.arguments.size!=6 || n.typeArguments.isNotEmpty() || n.enclosingExpression!=null || n.classBody!=null ||
                        n.arguments.any { tr.getTypeMirror(TreePath(p,it))?.kind !in primitives })return null
                    val e=typeEdit(n.identifier) ?:return null
                    return Known(listOf(n.identifier),null,if(old)listOf(e)else emptyList(),"box")
                }
                fun box(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val built=fresh(p)
                    if(built!=null)return built
                    val t=p.leaf as? IdentifierTree ?:return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val d=tr.getPath(v) ?:return null
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || !task.types.isSameType(v.asType(),native.asType()) ||
                        method(p)==null || method(d)!==method(p))return null
                    val decl=d.leaf as? VariableTree ?:return null
                    val i=decl.initializer ?:return null
                    val known=fresh(TreePath(d,i)) ?:return null
                    val e=typeEdit(decl.type) ?:return null
                    return Known(known.nodes+listOf(t,decl.type),v,known.edits+if(old)listOf(e)else emptyList(),"local-box")
                }
                data class Obs(val known:Known,val symbol:ExecutableElement,val span:IntRange)
                fun observeCall(p0:TreePath):Obs? {
                    val p=unwrap(p0)
                    val a=p.leaf as? MethodInvocationTree ?:return null
                    val s=a.methodSelect as? MemberSelectTree ?:return null
                    val path=TreePath(p,s)
                    val m=tr.getElement(path) as? ExecutableElement ?:return null
                    if(!exact(m) || m.parameters.isNotEmpty() || a.arguments.isNotEmpty() || a.typeArguments.isNotEmpty())return null
                    val r=span(s) ?:return null
                    if(!f.text.substring(r).endsWith("."+m.simpleName))return null
                    return Obs(box(TreePath(path,s.expression)) ?:return null,m,r)
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val scanned=mutableListOf<TreePath>()
                val localOwners=linkedSetOf<VariableElement>()
                val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun accept(t:Tree,known:Known,shape:String,extension:List<Edit> = emptyList()) {
                    known.owner?.let(localOwners::add)
                    covered.addAll(known.nodes)
                    hits.add(Hit(mark(t),known.shape+":"+shape,known.edits+extension))
                }
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(old && (q==owner || q.startsWith(owner+"."))) {
                            val r=span(t)
                            if(t.isStatic || q!=owner || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(owner)+"[ \t]*;"))) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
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
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val name=(t.methodSelect as? MemberSelectTree)?.identifier.toString()
                        val target=sizes[name]
                        if(target!=null) {
                            val o=observeCall(p)
                            if(o!=null && o.symbol.returnType.kind==TypeKind.DOUBLE) {
                                val edit=if(old && name!=target)listOf(Edit(o.span.last+1-name.length,o.span.last+1,target))else emptyList()
                                accept(t,o.known,target,edit)
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        val p=currentPath
                        scanned.add(p)
                        if(t.identifier.toString() in coordinates) {
                            val f=tr.getElement(p) as? VariableElement
                            if(f!=null && f.enclosingElement==vec && tr.getPath(f)==null && f.kind==ElementKind.FIELD &&
                                f.asType().kind==TypeKind.DOUBLE && f.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) &&
                                Modifier.STATIC !in f.modifiers) {
                                val o=observeCall(TreePath(p,t.expression))
                                if(o!=null && o.symbol.simpleName.contentEquals("getCenter") &&
                                    task.types.isSameType(o.symbol.returnType,vec.asType()))
                                    accept(t,o.known,"center:"+t.identifier)
                            }
                        }
                        super.visitMemberSelect(t,x)
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberReference(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e is VariableElement && e in localOwners) && p.leaf !in covered) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                result[f.file]=Row(hits,imports,blocked)
            }
            return Result(result,diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR })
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned AABB observation source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned AABB observation source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "owned AABB observation cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected owned AABB observation profile and two pinned Forge SDKs" }
        val old=Path.of(pieces[1]);val target=Path.of(pieces[2])
        val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,target)
        val root=projectDir.toAbsolutePath().normalize()
        val input=cohort(root)
        if(input.isEmpty()) PassResult(name,emptyList())
        else {
            val ex=RuleExecution()
            val a=inspect(input,old,true,ex)
            val hits=a.rows.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.match.refuse(reason) }
                return ex.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty()) PassResult(name,emptyList())
            else if(!a.valid || a.rows.values.any { it.blocked } || hits.any { it.owner==null })
                held("AABB observations require a fresh six-double native constructor, nonescaping owners and immediate scalar size or center coordinates")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping owned AABB observation edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted owned AABB observation did not rebind to the same stock AABB size or center primitive observation")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "owned AABB observation proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind native AABB scalar observations without changing midpoint arithmetic or input evaluation", it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"owned AABB observation proof failed"))
    }

    companion object {
        const val profile="forge-native-java-owned-aabb-observation-v1"
        private const val oldOwner="net.minecraft.util.math.AxisAlignedBB"
        private const val targetOwner="net.minecraft.world.phys.AABB"
        private val primitives=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
        private val coordinates=setOf("x","y","z")
        private val currentSizes=listOf("getXsize","getYsize","getZsize","getSize").associateWith { it }
        private val legacySizes=mapOf("getXSize" to "getXsize","getYSize" to "getYsize","getZSize" to "getZsize","getAverageEdgeLength" to "getSize")
    }
}
