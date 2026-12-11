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

/** Preserve the three distinct native AABB overlap overloads in closed source scope. */
internal class Forge1165BoxOverlapPass(private val marker:Path):Pass {
    override val name="Forge typed native AABB overlap"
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

    private data class Local(val method: MethodTree, val ordinal: Int, val role:Int)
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
            val names=if(old)oldTypes else targetTypes
            val native=names.map { requireNotNull(task.elements.getTypeElement(it)) }
            require(native.all { it.kind==ElementKind.CLASS && tr.getPath(it)==null })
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
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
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
                fun primitive(p:TreePath):Boolean=tr.getTypeMirror(p)?.kind in scalars
                fun unwrap(p0:TreePath):TreePath {
                    var p=p0
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun nominal(p:TreePath,role:Int):Edit? {
                    val r=span(p.leaf)?:return null
                    val owner=names[role]
                    if(tr.getElement(p)!=native[role] || f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,targetTypes[role])
                }
                fun constructor(p:TreePath,role:Int):Pair<Tree,Edit>? {
                    val c=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    val edit=nominal(TreePath(p,c.identifier),role)?:return null
                    val count=if(role==BOX)6 else 3
                    if(e.enclosingElement!=native[role] || e.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers ||
                        e.parameters.map { it.asType().kind }!=List(count) { TypeKind.DOUBLE } ||
                        c.arguments.size!=count || c.arguments.any { !primitive(TreePath(p,it)) } ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty())return null
                    return c.identifier to edit
                }
                data class Operand(val tree:Tree,val edit:Edit?,val recorded:VariableElement?,val observation:String)
                fun operand(p0:TreePath,role:Int):Operand? {
                    val p=unwrap(p0)
                    val direct=constructor(p,role)
                    if(direct!=null)return Operand(direct.first,direct.second,null,"fresh")
                    if(p.leaf !is IdentifierTree)return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val local=locals[v]?.takeIf { it.role==role && it.method===method(p) } ?:return null
                    return Operand(p.leaf,null,v,"local:${local.ordinal}:$role")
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
                        val role=native.indexOf(type(e?.asType()))
                        if(role>=0) {
                            val m=method(p)
                            val c=t.initializer?.let { constructor(unwrap(TreePath(p,it)),role) }
                            val decl=t.type?.let { TreePath(p,it) }
                            val a=decl?.let { nominal(it,role) }
                            if(e!=null && e.kind==ElementKind.LOCAL_VARIABLE && m!=null && c!=null && a!=null) {
                                val local=Local(m,locals.size,role)
                                locals[e]=local
                                allowed.add(decl.leaf);allowed.add(c.first)
                                hits.add(Hit(mark(t),"local:${local.ordinal}:$role",if(old)listOf(a,c.second)else emptyList()))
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
                        if(!t.isStatic && old && n in names) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && names.any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val rp=unwrap(TreePath(sp,s.expression))
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(e?.enclosingElement==native[BOX] || type(tr.getTypeMirror(rp))==native[BOX]) {
                                val left=operand(rp,BOX)
                                val right=mutableListOf<Operand>()
                                val shape=when {
                                    t.arguments.size==6 && e?.parameters?.map { it.asType().kind }==List(6){TypeKind.DOUBLE}
                                        && t.arguments.all { primitive(TreePath(p,it)) } -> "raw-six"
                                    t.arguments.size==1 && type(e?.parameters?.singleOrNull()?.asType())==native[BOX] -> {
                                        operand(TreePath(p,t.arguments[0]),BOX)?.let { right.add(it); "box" }
                                    }
                                    t.arguments.size==2 && e?.parameters?.map { type(it.asType()) }==listOf(native[VECTOR],native[VECTOR]) -> {
                                        val a=operand(TreePath(p,t.arguments[0]),VECTOR)
                                        val b=operand(TreePath(p,t.arguments[1]),VECTOR)
                                        if(a!=null && b!=null) { right.add(a);right.add(b);"points" } else null
                                    }
                                    else -> null
                                }
                                if(left!=null && shape!=null && e?.enclosingElement==native[BOX] && e.simpleName.contentEquals("intersects") &&
                                    s.identifier.contentEquals("intersects") && Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers &&
                                    e.returnType.kind==TypeKind.BOOLEAN && t.typeArguments.isEmpty() && !e.isVarArgs) {
                                    val all=listOf(left)+right
                                    all.forEach { op->allowed.add(op.tree);op.recorded?.let { observed.add(it) } }
                                    val proof=shape+":"+all.joinToString(":"){it.observation}
                                    hits.add(Hit(mark(t),proof,if(old)all.mapNotNull { it.edit } else emptyList()))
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
                    if((e in native || e in locals || e is VariableElement && e.enclosingElement in native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in names } ?:
                        scanned.firstOrNull { it.leaf.toString() in names }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production aabb-overlap source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production aabb-overlap source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "AABB-overlap cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected aabb-overlap profile and two independently pinned stock SDKs" }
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
                return held("AABB overlap requires exactly closed stock AABB/Vec3 operands; nullable, overridden, world-derived or escaping boxes remain unchanged")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping aabb-overlap source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted AABB overlap did not preserve exact overload, geometry and argument order")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "AABB-overlap proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind native AABB overlap without converting between box, six raw coordinates, and endpoint pair",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed aabb-overlap proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-aabb-overlap-v1"
        private const val BOX=0
        private const val VECTOR=1
        private val oldTypes=listOf("net.minecraft.util.math.AxisAlignedBB","net.minecraft.util.math.vector.Vector3d")
        private val targetTypes=listOf("net.minecraft.world.phys.AABB","net.minecraft.world.phys.Vec3")
        private val scalars=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
    }
}
