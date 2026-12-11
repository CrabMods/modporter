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

/** Remap the primitive packed chunk-key grammar; never construct a BlockPos or cross coordinate units. */
internal class Forge1165ChunkKeyPass(private val marker:Path):Pass {
    override val name="Forge typed primitive chunk key"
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
    private data class Hit(val outcome:RuleExecution.Match,val signature:String?,val edit:Edit?)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private fun signature(m:ExecutableElement?,tr:Trees,owner:String):String? {
        if(m==null || m.kind!=ElementKind.METHOD || !m.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
            m.typeParameters.isNotEmpty() || m.isVarArgs || tr.getPath(m)!=null) return null
        val declaring=m.enclosingElement as? TypeElement ?:return null
        if(!declaring.qualifiedName.contentEquals(owner) || tr.getPath(declaring)!=null) return null
        val n=m.simpleName.toString()
        val p=m.parameters.map { it.asType().kind }
        return when {
            n=="asLong" && p==listOf(TypeKind.INT,TypeKind.INT) && m.returnType.kind==TypeKind.LONG -> n
            n in setOf("getX","getZ") && p==listOf(TypeKind.LONG) && m.returnType.kind==TypeKind.INT -> n
            else -> null
        }
    }

    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Chunk-key attribution requires a full JDK" }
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
            val spellings=setOf("ChunkPos",owner)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val approvedQualifiers=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun hit(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun ownerType(e: javax.lang.model.element.Element?):Boolean =
                    e is TypeElement && e.qualifiedName.contentEquals(owner) && tr.getPath(e)==null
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
                        if(v==owner && old && !t.isStatic) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;"))) blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && (v.startsWith(owner+"."))) {
                            hits.add(Hit(hit(t),null,null))
                        }
                        // Skip lexical import types; no approved import remains in the projected Java.
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        val m=tr.getElement(currentPath) as? ExecutableElement
                        if(ownerType(m?.enclosingElement)) hits.add(Hit(hit(t),null,null))
                        super.visitMemberReference(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val path=currentPath
                        val m=tr.getElement(path) as? ExecutableElement
                        val s=t.methodSelect as? MemberSelectTree
                        val n=s?.identifier?.toString() ?: (t.methodSelect as? IdentifierTree)?.name?.toString()
                        val namedOwner=(m?.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals(owner)==true
                        val lexical=s?.expression?.toString()
                        if(n in names && (namedOwner || lexical==owner || (m==null && lexical=="ChunkPos" && imports.isNotEmpty()))) {
                            val matching=hit(t)
                            val sig=signature(m,tr,owner)
                            val r=s?.expression?.let(::span)
                            val good=s!=null && r!=null && sig!=null && t.typeArguments.isEmpty() &&
                                f.text.substring(r) in spellings &&
                                ownerType(tr.getElement(TreePath(TreePath(path,s),s.expression))) &&
                                t.arguments.map { tr.getTypeMirror(TreePath(path,it))?.kind }==
                                    (if(sig=="asLong") listOf(TypeKind.INT,TypeKind.INT) else listOf(TypeKind.LONG))
                            if(!good) hits.add(Hit(matching,null,null)) else {
                                approvedQualifiers.add(requireNotNull(s).expression)
                                hits.add(Hit(matching,sig,requireNotNull(r).let { Edit(it.first,it.last+1,targetType) }))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        if(old && ownerType(tr.getElement(currentPath)) && t !in approvedQualifiers) blocked=true
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        if(old && ownerType(tr.getElement(currentPath)) && t !in approvedQualifiers) blocked=true
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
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
                require(!Files.isSymbolicLink(f)) { "Redirected production chunk-key source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production chunk-key source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Chunk-key cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }



    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected chunk-key profile and two independently pinned stock SDKs" }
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
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.signature==null || it.edit==null })
                return held("Chunk keys require the exact native type-qualified primitive signature; no object overload, boxing or unrelated ChunkPos use")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.map { requireNotNull(it.edit) })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping chunk-key source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.signature==null || r.edit==null } } ||
                a.any { (p,u) -> u.hits.map { it.signature } !=
                    b.getValue(p).hits.map { it.signature } })
                return held("Emitted chunk key failed exact primitive target rebind; no source was rewritten")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Chunk-key input drift after proof"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Remap primitive packed chunk key",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed chunk-key proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-chunk-key-v1"
        private const val oldType="net.minecraft.util.math.ChunkPos"
        private const val targetType="net.minecraft.world.level.ChunkPos"
        private val names=setOf("asLong","getX","getZ")
    }
}
