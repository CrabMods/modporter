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

/** Rebind typed native packed coordinates while preserving the full 26/12/26 bit contract. */
internal class Forge1165PackedPositionDecodePass(private val marker:Path):Pass {
    override val name="Forge typed native packed position decoding"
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
            val blockName=if(old)"net.minecraft.util.math.BlockPos" else dest
            val vecName=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
            val block=requireNotNull(task.elements.getTypeElement(blockName))
            val vec=requireNotNull(task.elements.getTypeElement(vecName))
            val roles=setOf(block,vec)
            require(roles.all { tr.getPath(it)==null } && task.types.isSameType(block.superclass,vec.asType()))
            val mcp=old && block.enclosedElements.any { it.simpleName.contentEquals("fromLong") }
            val decoder=if(mcp)"fromLong" else "of"
            val repacker=if(mcp)"toLong" else "asLong"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val oldName:String,val newName:String,val owner:Tree,val memberEdit:Edit)
                data class Local(val method:MethodTree,val ordinal:Int)
                val locals=linkedMapOf<VariableElement,Local>()
                val observed=hashSetOf<VariableElement>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun range(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(t:TreePath):TreePath {
                    var p=t
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun whole(t:TreePath):TreePath {
                    var p=t
                    while((p.parentPath?.leaf as? ParenthesizedTree)?.expression===p.leaf)p=p.parentPath
                    return p
                }
                fun method(t:TreePath):MethodTree? {
                    var p:TreePath?=t
                    while(p!=null) {
                        when(val leaf=p.leaf) {
                            is MethodTree -> return leaf
                            is LambdaExpressionTree,is ClassTree -> return null
                        }
                        p=p.parentPath
                    }
                    return null
                }
                fun edit(t:Tree,oldSpelling:Set<String>,replacement:String):Edit?=range(t)?.let {
                    if(f.text.substring(it) in oldSpelling)Edit(it.first,it.last+1,replacement)else null
                }
                fun native(p:TreePath):ExecutableElement? {
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    if(e.kind!=ElementKind.METHOD || Modifier.PUBLIC !in e.modifiers || e.isVarArgs ||
                        e.typeParameters.isNotEmpty() || tr.getPath(e)!=null)return null
                    return e
                }
                fun stat(p:TreePath):Fact? {
                    val c=p.leaf as? MethodInvocationTree ?:return null
                    val s=c.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val e=native(sp) ?:return null
                    val n=e.simpleName.toString()
                    val k=if(mcp) unpack[n] else n.takeIf { it in unpack.values }
                    if(tr.getElement(TreePath(sp,s.expression))!=block || e.enclosingElement!=block ||
                        Modifier.STATIC !in e.modifiers || e.parameters.singleOrNull()?.asType()?.kind!=TypeKind.LONG ||
                        c.typeArguments.isNotEmpty() || !s.identifier.contentEquals(n) ||
                        c.arguments.singleOrNull()?.let { tr.getTypeMirror(TreePath(p,it))?.kind in integers }!=true ||
                        (if(n==decoder) !task.types.isSameType(e.returnType,block.asType()) else k==null || e.returnType.kind!=TypeKind.INT))return null
                    val to=if(n==decoder)"of" else requireNotNull(k)
                    val e2=edit(s,setOf("$blockName.$n","BlockPos.$n"),"$dest.$to") ?:return null
                    return Fact(n,to,s.expression,e2)
                }
                fun observation(p:TreePath):Pair<String,Edit?>? {
                    val recv=whole(p)
                    val callSelectPath=recv.parentPath ?:return null
                    val sel=callSelectPath.leaf as? MemberSelectTree ?:return null
                    val c=callSelectPath.parentPath?.leaf as? MethodInvocationTree ?:return null
                    if(sel.expression!==recv.leaf || c.methodSelect!==sel || c.arguments.isNotEmpty() || c.typeArguments.isNotEmpty())return null
                    val e=native(callSelectPath) ?:return null
                    if(Modifier.STATIC in e.modifiers || e.parameters.isNotEmpty() || !sel.identifier.contentEquals(e.simpleName))return null
                    val n=e.simpleName.toString()
                    if(n in unpack.values && e.enclosingElement==vec && e.returnType.kind==TypeKind.INT)return n to null
                    if(n==repacker && e.enclosingElement==block && e.returnType.kind==TypeKind.LONG) {
                        val r=range(sel) ?:return null
                        val text=f.text.substring(r)
                        if(!text.endsWith(".$n"))return null
                        return "asLong" to Edit(r.last+1-n.length,r.last+1,"asLong")
                    }
                    return null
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
                        val init=t.initializer?.let { unwrap(TreePath(p,it)) }
                        val op=init?.let(::stat)?.takeIf { it.oldName==decoder }
                        val m=method(p)
                        val type=t.type?.let { edit(it,setOf(blockName,"BlockPos"),dest) }
                        if(e?.kind==ElementKind.LOCAL_VARIABLE && m!=null && init!=null && op!=null && type!=null &&
                            tr.getElement(TreePath(p,t.type))==block) {
                            val ordinal=locals.size
                            locals[e]=Local(m,ordinal)
                            allowed.add(t.type);allowed.add(op.owner);allowed.add(init.leaf)
                            hits.add(Hit(mark(init.leaf),"decode-local:$ordinal",if(old)listOf(type,op.memberEdit)else emptyList()))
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
                        if(!t.isStatic && old && n in setOf(blockName,vecName)) {
                            val r=range(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && roles.any { n.startsWith(it.qualifiedName.toString()+".") }) {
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
                            if(tr.getElement(q)==block || e?.enclosingElement==block && Modifier.STATIC in e.modifiers) {
                                val fct=stat(p)
                                val read=if(fct?.oldName==decoder)observation(p) else null
                                if(t !in allowed) {
                                    if(fct!=null && (fct.oldName!=decoder || read!=null)) {
                                        allowed.add(fct.owner)
                                        val match=if(read==null)"static:${fct.newName}" else "decode-read:${read.first}"
                                        hits.add(Hit(mark(t),match,if(old)listOfNotNull(fct.memberEdit,read?.second)else emptyList()))
                                    } else hits.add(Hit(mark(t),null,emptyList()))
                                }
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        val p=currentPath
                        scanned.add(p)
                        val variable=tr.getElement(p)
                        val l=locals[variable]
                        if(l!=null) {
                            val read=observation(p)
                            if(read==null || method(p)!==l.method) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else {
                                observed.add(requireNotNull(variable) as VariableElement)
                                hits.add(Hit(mark(t),"local-read:${l.ordinal}:${read.first}",if(old)listOfNotNull(read.second)else emptyList()))
                            }
                        }
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                if(locals.keys.any { it !in observed })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in roles || e is VariableElement && e.enclosingElement in roles) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(blockName,vecName) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production packed-position decoding source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production packed-position decoding source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Packed-position decoding cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected packed-position decoding profile and two independently pinned stock SDKs" }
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
                return held("Packed positions require an exact primitive packed value and native axis reads or repacking; escaped, nullable or cross-scope position values are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping packed-position decoding source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted position decode did not bind the same stock primitive and observation roles")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Packed-position decoding proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind native packed position decoding without changing signed axes or the encoded long",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed packed-position decoding proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-packed-position-decode-v1"
        private const val dest="net.minecraft.core.BlockPos"
        private val integers=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
        private val unpack=mapOf("unpackX" to "getX","unpackY" to "getY","unpackZ" to "getZ")
    }
}
