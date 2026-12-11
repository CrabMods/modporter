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

/** Maps exact ChunkPos bounds without changing the coordinate unit or admitting an arbitrary position receiver. */
internal class Forge1165ChunkBoundsPass(private val marker:Path):Pass {
    override val name="Forge typed closed chunk bounds"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE){
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val from:Int,val to:Int,val after:String)
    private data class RootBlock(val origin:VariableElement?=null,val use:Tree?=null,val edits:List<Edit> = emptyList())
    private data class Chunk(
        val local:VariableElement,
        val method:MethodTree,
        val usesBlock:Boolean,
        val block:RootBlock,
        val edits:MutableList<Edit>,
        val observers:MutableList<String> = mutableListOf(),
        var escaped:Boolean=false,
    )
    private data class Hit(val outcome:RuleExecution.Match,val chunk:Chunk?)
    private data class FileResult(val hits:List<Hit>,val imports:Map<String,Edit>,val blocked:Boolean)
    private fun qn(m:javax.lang.model.type.TypeMirror?):String? =
        ((m as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()
    private fun ancestors(p:TreePath)=generateSequence(p) { it.parentPath }.map { it.leaf }
    private fun method(p:TreePath)=ancestors(p).filterIsInstance<MethodTree>().firstOrNull()

    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,trace:RuleExecution):Pair<Map<Path,FileResult>,Boolean>{
        val jc=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Chunk bounds needs a full JDK" }
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        jc.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val byUri=sources.associateBy { it.file.toUri() }
            val task=jc.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val tr=Trees.instance(task)
            val chunkType=if(old) oldChunk else targetChunk
            val blockType=if(old) oldBlock else targetBlock
            val chunkNames=setOf("ChunkPos",chunkType)
            val blockNames=setOf("BlockPos",blockType)
            val getters=if(old) legacyNames else modernNames
            val result=linkedMapOf<Path,FileResult>()
            for(u in units) {
                val f=byUri.getValue(u.sourceFile.toUri())
                val hits=mutableListOf<Hit>()
                val imports=linkedMapOf<String,Edit>()
                val pos=tr.sourcePositions
                val knownTypes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun edit(t:Tree,allowed:Set<String>,to:String):Edit?=span(t)?.let {
                    if(f.text.substring(it) in allowed) Edit(it.first,it.last+1,to) else null
                }
                fun mark(t:Tree)=trace.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun binary(c:ExecutableElement?,owner:String):Boolean {
                    if(c==null || tr.getPath(c)!=null || Modifier.PUBLIC !in c.modifiers) return false
                    val t=c.enclosingElement as? TypeElement ?:return false
                    return t.qualifiedName.contentEquals(owner) && tr.getPath(t)==null
                }
                fun primitiveArgs(p:TreePath, c:NewClassTree,count:Int)=c.arguments.size==count &&
                    c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind==TypeKind.INT }
                fun nativeNew(p:TreePath,owner:String):Pair<NewClassTree,ExecutableElement>? {
                    val n=p.leaf as? NewClassTree ?:return null
                    val c=tr.getElement(p) as? ExecutableElement ?:return null
                    return if(n.classBody==null && n.enclosingExpression==null && n.typeArguments.isEmpty() &&
                        c.kind==ElementKind.CONSTRUCTOR && binary(c,owner)) n to c else null
                }
                fun blockShape(p:TreePath,declared:Tree?):List<Edit>? {
                    val (t,m)=nativeNew(p,blockType) ?:return null
                    if(m.parameters.map { it.asType().kind }!=List(3) { TypeKind.INT } || !primitiveArgs(p,t,3)) return null
                    val edits=if(!old) emptyList() else listOf(
                        edit(t.identifier,blockNames,targetBlock) ?:return null,
                    ) + listOfNotNull(declared?.let { edit(it,blockNames,targetBlock) ?:return null })
                    knownTypes.add(t.identifier)
                    if(declared!=null)knownTypes.add(declared)
                    return edits
                }
                fun corner(p:TreePath,where:MethodTree):RootBlock? {
                    blockShape(p,null)?.let { return RootBlock(edits=it) }
                    val ident=p.leaf as? IdentifierTree ?:return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in v.modifiers || qn(v.asType())!=blockType) return null
                    val decl=tr.getPath(v) ?:return null
                    val node=decl.leaf as? VariableTree ?:return null
                    if(method(decl)!==where) return null
                    val init=node.initializer ?:return null
                    val edits=blockShape(TreePath(decl,init),node.type) ?:return null
                    return RootBlock(v,ident,edits)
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
                        val path=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && path.substringAfterLast('.')=="net")blocked=true
                        if(old && !t.isStatic && path in setOf(chunkType,blockType)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(path)+"[ \\t]*;"))) blocked=true
                            else imports[path]=Edit(r.first,r.last+1,"")
                        }
                    }
                    override fun visitNewClass(t:NewClassTree,x:Unit) {
                        val p=currentPath
                        val ctor=tr.getElement(p) as? ExecutableElement
                        val own=(ctor?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        val spelling=t.identifier.toString()
                        if(own==chunkType || spelling==chunkType || (ctor==null && spelling=="ChunkPos" && chunkType in imports)) {
                            val hit=mark(t)
                            fun nativeChunk():Chunk? {
                                val (n,c)=nativeNew(p,chunkType) ?:return null
                                val decl=p.parentPath ?:return null
                                val v=decl.leaf as? VariableTree ?:return null
                                val e=tr.getElement(decl) as? VariableElement ?:return null
                                if(v.initializer!==t || e.kind!=ElementKind.LOCAL_VARIABLE || qn(e.asType())!=chunkType) return null
                                val method=method(decl) ?:return null
                                val withBlock=c.parameters.singleOrNull()?.let { qn(it.asType())==blockType }==true
                                val shape=if(withBlock) {
                                    val b=n.arguments.singleOrNull() ?:return null
                                    corner(TreePath(p,b),method) ?:return null
                                } else {
                                    if(c.parameters.map { it.asType().kind }!=List(2) { TypeKind.INT } || !primitiveArgs(p,n,2))return null
                                    RootBlock()
                                }
                                val edits=(if(!old) emptyList() else listOf(
                                    edit(n.identifier,chunkNames,targetChunk) ?:return null,
                                    edit(v.type,chunkNames,targetChunk) ?:return null
                                )) + shape.edits
                                knownTypes.add(n.identifier);knownTypes.add(v.type)
                                return Chunk(e,method,withBlock,shape,edits.toMutableList())
                            }
                            hits.add(Hit(hit,nativeChunk()))
                        }
                        super.visitNewClass(t,x)
                    }
                }.scan(u,Unit)
                val chunks=hits.mapNotNull { it.chunk?.let { c->c.local to c } }.toMap()
                val blockVariables=chunks.values.mapNotNull { it.block.origin }.toSet()
                val admittedBlockUses=chunks.values.mapNotNull { it.block.use }.toSet()
                val editsBlock=chunks.values.any { it.usesBlock }
                object:TreePathScanner<Unit,Unit>() {
                    fun checkType(p:TreePath) {
                        val t=tr.getElement(p) as? TypeElement ?:return
                        if(old && (t.qualifiedName.contentEquals(chunkType) || (editsBlock && t.qualifiedName.contentEquals(blockType))) &&
                            p.leaf !in knownTypes) blocked=true
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {}
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        checkType(currentPath)
                        super.visitMemberSelect(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        val p=currentPath
                        checkType(p)
                        val symbol=tr.getElement(p)
                        if(symbol in blockVariables && t !in admittedBlockUses)blocked=true
                        val c=chunks[symbol]
                        if(c!=null) {
                            fun observe():Boolean {
                                if(ancestors(p).takeWhile { it!==c.method }.any { it is LambdaExpressionTree || it is MethodTree || it is ClassTree }) return false
                                val selPath=p.parentPath ?:return false
                                val select=selPath.leaf as? MemberSelectTree ?:return false
                                val callPath=selPath.parentPath ?:return false
                                val call=callPath.leaf as? MethodInvocationTree ?:return false
                                val sym=tr.getElement(callPath) as? ExecutableElement ?:return false
                                val before=select.identifier.toString()
                                val after=getters[before] ?:return false
                                if(select.expression!==t || call.methodSelect!==select || call.arguments.isNotEmpty() ||
                                    call.typeArguments.isNotEmpty() || !binary(sym,chunkType) || Modifier.STATIC in sym.modifiers ||
                                    sym.returnType.kind!=TypeKind.INT || sym.parameters.isNotEmpty())return false
                                if(old && before!=after) {
                                    val r=span(select) ?:return false
                                    if(!f.text.substring(r).endsWith("."+before)) return false
                                    c.edits.add(Edit(r.last+1-before.length,r.last+1,after))
                                }
                                c.observers.add(after)
                                return true
                            }
                            if(!observe())c.escaped=true
                        }
                        super.visitIdentifier(t,x)
                    }
                }.scan(u,Unit)
                result[f.file]=FileResult(hits,imports,blocked)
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
                require(!Files.isSymbolicLink(f)) { "Redirected production chunk bounds source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production chunk bounds source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Chunk bounds cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir:Path,write:Boolean):PassResult {
        return try {
            val raw=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val values=raw.removeSuffix("\n").split('\n')
            require(values.size==3 && values[0]==profile) { "Expected native chunk-bounds profile plus two pinned SDKs" }
            val a=Path.of(values[1]);val b=Path.of(values[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(a,b)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if(before.isEmpty())return PassResult(name,emptyList())
            val trace=RuleExecution()
            val (old,valid)=check(before,a,true,trace)
            val hits=old.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return trace.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty())return PassResult(name,emptyList())
            if(!valid || old.values.any { it.blocked } || hits.any { it.chunk?.let { c->c.escaped || c.observers.isEmpty() }!=false })
                return held("Chunk bounds require an exact fresh chunk, an exact fresh BlockPos if used, and only closed local primitive bound observations")
            val output=before.map { f->
                val group=old.getValue(f.file)
                val chunks=group.hits.map { requireNotNull(it.chunk) }
                val imports=if(chunks.isEmpty()) emptyList() else
                    listOfNotNull(group.imports[oldChunk],group.imports[oldBlock]?.takeIf { chunks.any { it.usesBlock } })
                val edits=(imports+chunks.flatMap { it.edits }).distinct().sortedByDescending { it.from }
                require(edits.zipWithNext().all { (x,y)->y.to<=x.from }) { "Overlapping chunk-bounds source edits" }
                f.copy(text=edits.fold(f.text) { s,e->s.replaceRange(e.from,e.to,e.after) })
            }
            val (now,targetValid)=check(output,b,false,RuleExecution())
            fun sig(r:FileResult)=r.hits.map { h->h.chunk?.let { q->Triple(q.usesBlock,q.block.origin!=null,q.observers.toList()) } }
            if(!targetValid || now.values.any { g->g.blocked || g.hits.any { it.chunk?.escaped!=false } } ||
                old.any { (p,s)->sig(s)!=sig(now.getValue(p)) })
                return held("Chunk-bounds target evidence did not rebind to the same units and primitive observations")
            val plans=before.zip(output).filter { (x,y)->x.text!=y.text }
                .map { (x,y)->Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(cohort(root)==before && Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==raw) {
                    "Chunk bounds input drift after verification"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            old.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            trace.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Remap exact horizontal native chunk bounds without changing units",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch(e:Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Chunk bounds proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-chunk-bounds-v1"
        private const val oldChunk="net.minecraft.util.math.ChunkPos"
        private const val oldBlock="net.minecraft.util.math.BlockPos"
        private const val targetChunk="net.minecraft.world.level.ChunkPos"
        private const val targetBlock="net.minecraft.core.BlockPos"
        private val modernNames=listOf("getMinBlockX","getMaxBlockX","getMinBlockZ","getMaxBlockZ").associateWith { it }
        private val legacyNames=modernNames+mapOf("getXStart" to "getMinBlockX","getXEnd" to "getMaxBlockX",
            "getZStart" to "getMinBlockZ","getZEnd" to "getMaxBlockZ")
    }
}
