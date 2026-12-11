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

/** Move only fresh static native borders with proven non-clipped extents and scalar observation. */
internal class Forge1165OwnedWorldBorderPass(private val marker:Path):Pass {
    override val name="Forge typed owned non-clipping WorldBorder"
    override val order=99
    private val active=profile
    override val registeredRuleIds=setOf(active)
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
            val names=mapOf("border" to (if(old)"net.minecraft.world.border.WorldBorder" else "net.minecraft.world.level.border.WorldBorder"),
                "pos" to (if(old)"net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"),
                "shape" to (if(old)"net.minecraft.util.math.shapes.VoxelShape" else "net.minecraft.world.phys.shapes.VoxelShape"))
            val native=names.mapValues { requireNotNull(task.elements.getTypeElement(it.value)) }
            require(native.values.all { tr.getPath(it)==null })
            val replacements=mapOf("border" to "net.minecraft.world.level.border.WorldBorder","pos" to "net.minecraft.core.BlockPos")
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
                fun mark(t:Tree)=execution.match(active,source.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun bind(e:ExecutableElement?,owner:String,static:Boolean,params:List<String>,returns:String):Boolean =
                    e!=null && e.enclosingElement==native[owner] && tr.getPath(e)==null &&
                        !e.isVarArgs && e.typeParameters.isEmpty() && Modifier.PUBLIC in e.modifiers &&
                        (Modifier.STATIC in e.modifiers)==static && e.parameters.map { it.asType().toString() }==params &&
                        e.returnType.toString()==returns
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
                    val sel=t.methodSelect as? MemberSelectTree ?:return false
                    val e=tr.getElement(TreePath(path,sel)) as? ExecutableElement ?:return false
                    return e.enclosingElement==native["border"] && sel.identifier.toString() in selectors
                }
                fun method(path:TreePath):Boolean {
                    val m=path.leaf as? MethodTree ?:return false
                    val b=m.body ?:return false
                    if(b.statements.size!=5)return false
                    val block=TreePath(path,b)
                    val decl=b.statements.first() as? VariableTree ?:return false
                    val declPath=TreePath(block,decl)
                    val v=tr.getElement(declPath) as? VariableElement ?:return false
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || v.asType().toString()!=names["border"] || !allowType(decl.type,"border"))return false
                    val start=TreePath(declPath,decl.initializer ?:return false)
                    val c=start.leaf as? NewClassTree ?:return false
                    val ctor=tr.getElement(start) as? ExecutableElement ?:return false
                    if(!bind(ctor,"border",false,emptyList(),"void") || ctor.kind!=ElementKind.CONSTRUCTOR ||
                        c.typeArguments.isNotEmpty() || c.arguments.isNotEmpty() || c.enclosingExpression!=null ||
                        c.classBody!=null || !allowType(c.identifier,"border"))return false
                    ownedVars.add(v)
                    fun lookup(q:TreePath):Boolean=q.leaf is IdentifierTree && tr.getElement(q)==v && approvedRefs.add(q.leaf)
                    fun cert(p:TreePath,candidates:Set<String>,params:List<String>,returns:String,rename:String): MethodInvocationTree? {
                        val n=p.leaf as? MethodInvocationTree ?:return null
                        val s=n.methodSelect as? MemberSelectTree ?:return null
                        val before=s.identifier.toString().takeIf { it in candidates } ?:return null
                        val (call,recv)=selector(p,before,"border",params,returns) ?:return null
                        if(!lookup(recv))return null
                        if(old && before!=rename) {
                            val r=span(s) ?:return null
                            val a=r.last+1-before.length
                            if(a<r.first || source.text.substring(a,r.last+1)!=before)return null
                            edits.add(Edit(a,r.last+1,rename))
                        }
                        return call
                    }
                    fun number(t:ExpressionTree):Number? {
                        if(t is LiteralTree)return t.value as? Number
                        if(t is UnaryTree && t.kind==Tree.Kind.UNARY_MINUS) {
                            val n=(t.expression as? LiteralTree)?.value as? Number ?:return null
                            return when(n) { is Int -> -n; is Double -> -n; else -> null }
                        }
                        return null
                    }
                    fun step(i:Int,n:Set<String>,params:List<String>,target:String):List<ExpressionTree>? {
                        val t=b.statements[i] as? ExpressionStatementTree ?:return null
                        val call=cert(TreePath(TreePath(block,t),t.expression),n,params,"void",target) ?:return null
                        hits.add(mark(call))
                        return call.arguments
                    }
                    val args=step(1,setOf("setCenter"),listOf("double","double"),"setCenter") ?:return false
                    val x=number(args[0]) as? Double ?:return false
                    val z=number(args[1]) as? Double ?:return false
                    val cap=number((step(2,if(old)setOf("setSize","setAbsoluteMaxSize") else setOf("setAbsoluteMaxSize"),
                        listOf("int"),"setAbsoluteMaxSize") ?:return false).single()) as? Int ?:return false
                    val diameter=number((step(3,if(old)setOf("setTransition","setSize") else setOf("setSize"),
                        listOf("double"),"setSize") ?:return false).single()) as? Double ?:return false
                    if(!x.isFinite() || !z.isFinite() || !diameter.isFinite() || cap !in 1..29999984 ||
                        diameter<=0.0 || diameter>6.0E7 || kotlin.math.abs(x)+diameter/2>cap ||
                        kotlin.math.abs(z)+diameter/2>cap)return false
                    signatures.add("clipped:false:${x.toRawBits()}:${z.toRawBits()}:$cap:${diameter.toRawBits()}")
                    fun scalar(p:TreePath,depth:Int=0):Boolean {
                        if(depth>40)return false
                        when(val e=p.leaf) {
                            is ParenthesizedTree -> return scalar(TreePath(p,e.expression),depth+1)
                            is BinaryTree -> return e.kind in expressions &&
                                scalar(TreePath(p,e.leftOperand),depth+1) && scalar(TreePath(p,e.rightOperand),depth+1)
                            is LiteralTree -> return e.value is Int || e.value is Double || e.value is String || e.value is Boolean
                        }
                        val n=p.leaf as? MethodInvocationTree ?:return false
                        val s=n.methodSelect as? MemberSelectTree ?:return false
                        val name=s.identifier.toString()
                        if(name in setOf("contains","isWithinBounds")) {
                            val obs=cert(p,if(old)setOf("contains","isWithinBounds") else setOf("isWithinBounds"),
                                listOf(names.getValue("pos")),"boolean","isWithinBounds") ?:return false
                            val q=TreePath(p,obs.arguments.single())
                            val pos=q.leaf as? NewClassTree ?:return false
                            val e=tr.getElement(q) as? ExecutableElement ?:return false
                            if(!bind(e,"pos",false,listOf("int","int","int"),"void") || e.kind!=ElementKind.CONSTRUCTOR ||
                                pos.typeArguments.isNotEmpty() || pos.classBody!=null || pos.enclosingExpression!=null ||
                                !pos.arguments.all { tr.getTypeMirror(TreePath(q,it))?.kind==TypeKind.INT } ||
                                !allowType(pos.identifier,"pos"))return false
                            signatures.add("contains");hits.add(mark(obs));return true
                        }
                        if(name=="isEmpty") {
                            val (_,q)=selector(p,"isEmpty","shape",emptyList(),"boolean") ?:return false
                            val obs=cert(q,if(old)setOf("getShape","getCollisionShape") else setOf("getCollisionShape"),
                                emptyList(),names.getValue("shape"),"getCollisionShape") ?:return false
                            signatures.add("shape:isEmpty");hits.add(mark(obs));return true
                        }
                        val ret=when(tr.getTypeMirror(p)?.kind) { TypeKind.INT -> "int"; TypeKind.DOUBLE -> "double"; else->return false }
                        val to=if(ret=="int") {
                            if(name in setOf("getSize","getAbsoluteMaxSize"))"getAbsoluteMaxSize" else return false
                        } else when(name) {
                            "getSize","getDiameter" -> "getSize"
                            "minX","getMinX" -> "getMinX"
                            "maxX","getMaxX" -> "getMaxX"
                            "minZ","getMinZ" -> "getMinZ"
                            "maxZ","getMaxZ" -> "getMaxZ"
                            "getCenterX","getCenterZ" -> name
                            else ->return false
                        }
                        val obs=cert(p,if(old)setOf(name) else setOf(to),emptyList(),ret,to) ?:return false
                        signatures.add("scalar:$to:$ret");hits.add(mark(obs));return true
                    }
                    val tail=b.statements.last() as? ReturnTree ?:return false
                    return scalar(TreePath(TreePath(block,tail),tail.expression ?:return false)) && signatures.last().let {
                        it=="contains" || it.startsWith("scalar:") || it.startsWith("shape:")
                    }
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
                        if(t.isStatic && replacements.keys.any { n.startsWith(names.getValue(it)+".") }) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production stack-transfer source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production stack-transfer source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Stack-transfer cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==active) { "Expected owned stationary WorldBorder profile and two independently pinned stock SDKs" }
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
                return held("WorldBorder requires a fresh exact stationary local, explicit finite center, positive diameter and absolute cap with no clipping; changing extents, callbacks, borrowed worlds and escaped shapes are held")
            val after=beforeChecks.map { r ->
                val edits=r.edits.distinct().sortedBy { it.a }
                require(edits.zipWithNext().all { (x,y) -> x.b<=y.a && x.a<y.a }) { "Overlapping stationary WorldBorder edits" }
                r.source.copy(text=edits.asReversed().fold(r.source.text) { t,e -> t.replaceRange(e.a,e.b,e.value) })
            }
            val (targetResults,newValid)=check(after,new,false,RuleExecution())
            if(!newValid || targetResults.any { it.blocked } || targetResults.map { it.signatures }!=beforeChecks.map { it.signatures })
                return held("Stationary WorldBorder did not rebind to exact paired numeric roles and native predicates")
            val plans=before.zip(after).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Stationary WorldBorder proof input drift"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            beforeChecks.filter { it.source.file in io.written }.flatMap { it.hits }.forEach { it.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move a closed non-clipping native WorldBorder while preserving distinct absolute cap and diameter roles",it.before,it.after,Confidence.HIGH,active)
            },errors=io.errors))
        } catch(e:Exception) { PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed stationary WorldBorder proof failed")) }
    }

    companion object {
        const val profile="forge-native-java-owned-stationary-world-border-v1"
        private val selectors=setOf("setCenter","setSize","setTransition","setAbsoluteMaxSize","getSize","getDiameter","getAbsoluteMaxSize",
            "minX","maxX","minZ","maxZ","getMinX","getMaxX","getMinZ","getMaxZ","getCenterX","getCenterZ",
            "contains","isWithinBounds","getShape","getCollisionShape")
        private val expressions=setOf(Tree.Kind.PLUS,Tree.Kind.MINUS,Tree.Kind.MULTIPLY,Tree.Kind.CONDITIONAL_AND,
            Tree.Kind.CONDITIONAL_OR,Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO)
    }
}
