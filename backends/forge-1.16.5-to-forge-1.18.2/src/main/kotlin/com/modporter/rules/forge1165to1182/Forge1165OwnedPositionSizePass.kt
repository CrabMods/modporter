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


/** Rebind stock BlockPos subtraction and integer offsets only for closed owned local positions. */
internal class Forge1165OwnedPositionSizePass(private val marker:Path):Pass {
    override val name="Forge typed native owned position size"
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
            val vec=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val backing=requireNotNull(task.elements.getTypeElement(vec))
            require(tr.getPath(native)==null && tr.getPath(backing)==null)
            val legacy=old && native.enclosedElements.filterIsInstance<ExecutableElement>().any {
                it.simpleName.contentEquals("add") && it.parameters.map { p->p.asType().kind }==List(3){TypeKind.INT} &&
                    task.types.isSameType(it.returnType,native.asType())
            }
            val offset=if(legacy)"add" else "offset"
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
                fun exact(e:ExecutableElement?,declaring:TypeElement):Boolean =
                    e?.enclosingElement==declaring && tr.getPath(e)==null && Modifier.PUBLIC in e.modifiers &&
                        Modifier.STATIC !in e.modifiers && !e.isVarArgs && e.typeParameters.isEmpty()
                fun method(p:TreePath)=generateSequence(p){it.parentPath}.map{it.leaf}
                    .firstOrNull { it is MethodTree || it is LambdaExpressionTree || it is ClassTree } as? MethodTree
                fun stockType(t:Tree):Edit? {
                    val rng=span(t) ?:return null
                    if(f.text.substring(rng) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(rng.first,rng.last+1,targetOwner)
                }
                data class Known(val refs:List<Tree>,val vars:Set<VariableElement>,val edits:List<Edit>,val shape:String) {
                    fun join(other:Known,suffix:String)=Known(refs+other.refs,vars+other.vars,edits+other.edits,
                        "("+shape+suffix+other.shape+")")
                }
                fun owned(input:TreePath,at:MethodTree,depth:Int=0):Known? {
                    if(depth>=12)return null
                    val p=unwrap(input)
                    return when(val t=p.leaf) {
                        is IdentifierTree -> {
                            val el=tr.getElement(p) as? VariableElement ?:return null
                            val path=tr.getPath(el) ?:return null
                            val d=path.leaf as? VariableTree ?:return null
                            if(el.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in el.modifiers ||
                                !task.types.isSameType(el.asType(),native.asType()) || method(path)!==at)return null
                            val typeEdit=stockType(d.type) ?:return null
                            val init=d.initializer ?:return null
                            val a=owned(TreePath(path,init),at,depth+1) ?:return null
                            Known(a.refs+listOf(d.type,t),a.vars+el,a.edits+if(old)listOf(typeEdit)else emptyList(),a.shape)
                        }
                        is NewClassTree -> {
                            val e=tr.getElement(p) as? ExecutableElement ?:return null
                            if(!exact(e,native) || e.kind!=ElementKind.CONSTRUCTOR ||
                                e.parameters.map{it.asType().kind}!=List(3){TypeKind.INT} || t.classBody!=null ||
                                t.enclosingExpression!=null || t.typeArguments.isNotEmpty() || t.arguments.size!=3 ||
                                t.arguments.any { tr.getTypeMirror(TreePath(p,it))?.kind !in integral })return null
                            val ed=stockType(t.identifier) ?:return null
                            Known(listOf(t.identifier),emptySet(),if(old)listOf(ed)else emptyList(),"III")
                        }
                        is MethodInvocationTree -> {
                            val s=t.methodSelect as? MemberSelectTree ?:return null
                            val sp=TreePath(p,s)
                            val e=tr.getElement(sp) as? ExecutableElement ?:return null
                            if(!exact(e,native) || !task.types.isSameType(e.returnType,native.asType()) ||
                                t.typeArguments.isNotEmpty())return null
                            val receiver=owned(TreePath(sp,s.expression),at,depth+1) ?:return null
                            val n=e.simpleName.toString()
                            val r=span(s) ?:return null
                            if(!f.text.substring(r).endsWith("."+n))return null
                            when(n) {
                                "subtract" -> {
                                    val el=e.parameters.singleOrNull() ?:return null
                                    if(!task.types.isSameType(el.asType(),backing.asType()) || t.arguments.size!=1)return null
                                    val rhs=owned(TreePath(p,t.arguments.single()),at,depth+1) ?:return null
                                    receiver.join(rhs,"-subtract-")
                                }
                                offset -> {
                                    if(e.parameters.map { it.asType().kind }!=List(3){TypeKind.INT} || t.arguments.size!=3 ||
                                        t.arguments.any { tr.getTypeMirror(TreePath(p,it))?.kind !in integral })return null
                                    val ed=if(old && legacy)listOf(Edit(r.last+1-n.length,r.last+1,"offset"))else emptyList()
                                    receiver.copy(edits=receiver.edits+ed,shape=receiver.shape+"-offset")
                                }
                                else -> null
                            }
                        }
                        else -> null
                    }
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>();val ownedVars=linkedSetOf<VariableElement>()
                val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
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
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null && s.identifier.toString() in axes && t.arguments.isEmpty() && t.typeArguments.isEmpty()) {
                            val sp=TreePath(p,s)
                            val m=tr.getElement(sp) as? ExecutableElement
                            val at=method(p)
                            if(m!=null && (exact(m,backing) || exact(m,native)) && m.parameters.isEmpty() &&
                                m.returnType.kind==TypeKind.INT && at!=null) {
                                val k=owned(TreePath(sp,s.expression),at)
                                if(k!=null && "-subtract-" in k.shape && "-offset" in k.shape) {
                                    ownedVars.addAll(k.vars);covered.addAll(k.refs)
                                    hits.add(Hit(mark(t),k.shape+"|"+s.identifier,k.edits))
                                }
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
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberReference(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e==backing || e is VariableElement && e in ownedVars) && p.leaf !in covered) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned position size source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned position size source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "owned position size cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected owned position size profile and two pinned Forge SDKs" }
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
                held("Position sizing requires exact fresh BlockPos operands, integer offsets and only primitive coordinate observations")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping owned position size edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted owned position size did not rebind to the same typed stock subtraction and integer offset")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "owned position size proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind owned BlockPos subtraction and integer offset without changing wrap or evaluation", it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"owned position size proof failed"))
    }

    companion object {
        const val profile="forge-native-java-owned-position-size-v1"
        private const val oldOwner="net.minecraft.util.math.BlockPos"
        private const val targetOwner="net.minecraft.core.BlockPos"
        private val integral=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val axes=setOf("getX","getY","getZ")
    }
}
