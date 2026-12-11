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

/** Closed XYZ coordinate NBT, separate from packed keys, block-state palettes and borrowed tags. */
internal class Forge1165KeyedPositionNbtPass(private val marker:Path):Pass {
    override val name="Forge typed closed XYZ position NBT"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val a:Int,val b:Int,val value:String)
    private data class Checked(val source:Snapshot,val edits:List<Edit>,val hits:List<RuleExecution.Match>,
                               val signatures:List<String>,val blocked:Boolean)

    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,execution:RuleExecution):Pair<List<Checked>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            val byUri=sources.associateBy { it.file.toUri() }
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val tr=Trees.instance(task)
            val names=mapOf(
                "util" to ("net.minecraft.nbt." + if(old)"NBTUtil" else "NbtUtils"),
                "compound" to ("net.minecraft.nbt." + if(old)"CompoundNBT" else "CompoundTag"),
                "pos" to if(old)"net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos",
                "xyz" to if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i",
                "tag" to ("net.minecraft.nbt." + if(old)"INBT" else "Tag"))
            val native=names.mapValues { requireNotNull(task.elements.getTypeElement(it.value)) }
            require(native.values.all { tr.getPath(it)==null })
            val replacements=mapOf("util" to "net.minecraft.nbt.NbtUtils","compound" to "net.minecraft.nbt.CompoundTag","pos" to "net.minecraft.core.BlockPos")
            val result=units.map { u ->
                val source=byUri.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val edits=mutableListOf<Edit>()
                val hits=mutableListOf<RuleExecution.Match>()
                val signatures=mutableListOf<String>()
                val scanned=mutableListOf<TreePath>()
                val supported=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val ownedVars=mutableSetOf<VariableElement>()
                val approvedRefs=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val checkedMethods=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>source.text.length)null else a.toInt() until b.toInt()
                }
                fun allowType(t:Tree,role:String):Boolean {
                    val r=span(t) ?:return false
                    val f=names.getValue(role)
                    if(source.text.substring(r) !in setOf(f,f.substringAfterLast('.')))return false
                    supported.add(t)
                    if(old)edits.add(Edit(r.first,r.last+1,replacements.getValue(role)))
                    return true
                }
                fun mark(t:Tree)=execution.match(profile,source.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun bind(e:ExecutableElement?,owner:String,static:Boolean,params:List<String>,returns:String):Boolean =
                    e!=null && e.enclosingElement==native[owner] && tr.getPath(e)==null &&
                        !e.isVarArgs && e.typeParameters.isEmpty() && Modifier.PUBLIC in e.modifiers &&
                        (Modifier.STATIC in e.modifiers)==static && e.parameters.map { it.asType().toString() }==params &&
                        e.returnType.toString()==returns
                fun typedNew(path:TreePath,role:String,args:List<String>):Boolean {
                    val t=path.leaf as? NewClassTree?:return false
                    val e=tr.getElement(path) as? ExecutableElement
                    return e?.kind==ElementKind.CONSTRUCTOR && bind(e,role,false,args,"void") &&
                        t.classBody==null && t.enclosingExpression==null && t.typeArguments.isEmpty() &&
                        t.arguments.map { tr.getTypeMirror(TreePath(path,it))?.toString() }==args && allowType(t.identifier,role)
                }
                fun isKey(t:Tree?):Boolean=(t as? LiteralTree)?.value.let { it is String && it.isNotEmpty() &&
                    it.length<=128 && it.all { ch -> ch in ' '..'~' } }
                fun selector(path:TreePath,name:String,owner:String,params:List<String>,returns:String,static:Boolean=false):Pair<MethodInvocationTree,TreePath>? {
                    val t=path.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(path,s)
                    val e=tr.getElement(sp) as? ExecutableElement
                    if(t.typeArguments.isNotEmpty() || s.identifier.toString()!=name || !bind(e,owner,static,params,returns))return null
                    return t to TreePath(sp,s.expression)
                }
                fun marker(path:TreePath):Boolean {
                    val t=path.leaf as? MethodInvocationTree ?:return false
                    val s=t.methodSelect as? MemberSelectTree ?:return false
                    val sp=TreePath(path,s)
                    val e=tr.getElement(sp) as? ExecutableElement
                    return e?.enclosingElement==native["util"] || tr.getElement(TreePath(sp,s.expression))==native["util"]
                }
                fun method(path:TreePath):Boolean {
                    val m=path.leaf as? MethodTree ?:return false
                    val block=m.body ?:return false
                    val methodBody=TreePath(path,block)
                    // All admitted owners are confined to this straight-line method schema.
                    val locals=linkedMapOf<VariableElement,String>()
                    val outer=names.getValue("compound")
                    val xyz=names.getValue("pos")
                    fun known(p:TreePath,kind:String):Boolean =
                        p.leaf is IdentifierTree && (tr.getElement(p) as? VariableElement)?.let { locals[it]==kind }==true &&
                            approvedRefs.add(p.leaf)
                    fun read(p:TreePath):Boolean {
                        val (t,q)=selector(p,"readBlockPos","util",listOf(outer),xyz,true)?:return false
                        if(tr.getElement(q)!=native["util"] || !allowType(q.leaf,"util"))return false
                        val arg=TreePath(p,t.arguments.single())
                        val sub=selector(arg,"getCompound","compound",listOf("java.lang.String"),outer)
                        val ok=known(arg,"compound") || typedNew(arg,"compound",emptyList()) || sub?.let { (k,v) ->
                            isKey(k.arguments.singleOrNull()) && known(v,"compound")
                        }==true
                        if(ok) {hits.add(mark(t));signatures.add("read")}
                        return ok
                    }
                    fun write(p:TreePath):Boolean {
                        val (t,q)=selector(p,"writeBlockPos","util",listOf(xyz),outer,true)?:return false
                        if(tr.getElement(q)!=native["util"] || !allowType(q.leaf,"util"))return false
                        val a=TreePath(p,t.arguments.single())
                        val ok=known(a,"pos") || typedNew(a,"pos",List(3){"int"})
                        if(ok) {hits.add(mark(t));signatures.add("write")}
                        return ok
                    }
                    for((index,statement) in block.statements.withIndex()) {
                        val sp=TreePath(methodBody,statement)
                        when(statement) {
                            is VariableTree -> {
                                val v=tr.getElement(sp) as? VariableElement?:return false
                                val p=TreePath(sp,statement.initializer?:return false)
                                val kind=when(v.asType().toString()) {
                                    outer -> "compound"
                                    xyz -> "pos"
                                    else -> return false
                                }
                                if(!allowType(statement.type,kind))return false
                                if(kind=="compound" && !typedNew(p,"compound",emptyList()) && !write(p))return false
                                if(kind=="pos" && !typedNew(p,"pos",List(3){"int"}) && !read(p))return false
                                locals[v]=kind
                                ownedVars.add(v)
                            }
                            is ExpressionStatementTree -> {
                                val p=TreePath(sp,statement.expression)
                                val put=selector(p,"put","compound",listOf("java.lang.String",names.getValue("tag")),names.getValue("tag"))
                                val putInt=selector(p,"putInt","compound",listOf("java.lang.String","int"),"void")
                                val (t,q)=put ?: putInt ?: return false
                                if(!known(q,"compound") || !isKey(t.arguments[0]))return false
                                val a=TreePath(p,t.arguments[1])
                                if(put!=null && !write(a))return false
                                if(putInt!=null && tr.getTypeMirror(a)?.toString()!="int")return false
                            }
                            is ReturnTree -> {
                                if(index!=block.statements.lastIndex)return false
                                val p=TreePath(sp,statement.expression?:return false)
                                val t=p.leaf as? MethodInvocationTree ?:return false
                                val sel=t.methodSelect as? MemberSelectTree ?:return false
                                val k=sel.identifier.toString()
                                if(k !in setOf("getX","getY","getZ"))return false
                                val (_,q)=selector(p,k,"xyz",emptyList(),"int")?:return false
                                if(!known(q,"pos") && !read(q))return false
                            }
                            else -> return false
                        }
                    }
                    return block.statements.lastOrNull() is ReturnTree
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
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(t.isStatic && n.startsWith(names.getValue("util")+".")) {
                            blocked=true; hits.add(mark(t))
                        }
                        if(old && !t.isStatic && n in names.filterKeys { it in replacements }.values) {
                            val r=span(t)
                            if(r==null || !source.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else edits.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        if(marker(currentPath)) {
                            val member=generateSequence(currentPath) { it.parentPath }.firstOrNull { it.leaf is MethodTree }
                            if(member==null || (checkedMethods.add(member.leaf) && !method(member))) {
                                blocked=true
                                hits.add(mark(t))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {scanned.add(currentPath);super.visitIdentifier(t,x)}
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {scanned.add(currentPath);super.visitMemberSelect(t,x)}
                }.scan(u,Unit)
                val editedTypes=names.filterKeys { it in replacements }.keys.map { native.getValue(it) }
                for(p in scanned) {
                    val resolved=tr.getElement(p)
                    if((resolved in editedTypes && p.leaf !in supported) ||
                        (resolved in ownedVars && p.leaf !in approvedRefs)) {
                        blocked=true; hits.add(mark(p.leaf))
                    }
                }
                Checked(source,if(hits.isEmpty())emptyList() else edits,hits,signatures,blocked)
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
                require(!Files.isSymbolicLink(f)) { "Redirected production position-nbt source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production position-nbt source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Position-NBT cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected position-nbt profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (beforeChecks,oldValid)=check(before,old,true,execution)
            val hits=beforeChecks.flatMap { it.hits }
            fun held(message:String):PassResult {
                hits.forEach { it.refuse(message) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(message)))
            }
            if(hits.isEmpty())return PassResult(name,emptyList())
            if(!oldValid || beforeChecks.any { it.blocked })
                return held("Position NBT requires non-null owned compounds and stock positions with only closed coordinate observations")
            val after=beforeChecks.map { r ->
                val edits=r.edits.distinct().sortedBy { it.a }
                require(edits.zipWithNext().all { (x,y) -> x.b<=y.a && x.a<y.a }) { "Overlapping position NBT edits" }
                r.source.copy(text=edits.asReversed().fold(r.source.text) { t,e -> t.replaceRange(e.a,e.b,e.value) })
            }
            val (targetResults,newValid)=check(after,new,false,RuleExecution())
            if(!newValid || targetResults.any { it.blocked } || targetResults.map { it.signatures }!=beforeChecks.map { it.signatures })
                return held("Position NBT output failed exact target ownership or native signature replay")
            val plans=before.zip(after).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Position NBT proof input drift"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            beforeChecks.filter { it.source.file in io.written }.flatMap { it.hits }.forEach { it.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Preserve owned XYZ compound reads with pinned native position ABI",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch(e:Exception) { PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed position NBT proof failed")) }
    }

    companion object {
        const val profile="forge-native-java-closed-position-nbt-v1"
    }
}
