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

/** Preserve only closed native Block hit/miss records; live RayTrace and legacy metadata are not migrated. */
internal class Forge1165OwnedHitResultPass(private val marker:Path):Pass {
    override val name="Forge typed owned block hit record"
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
            val oldNames=mapOf("hit" to "net.minecraft.util.math.BlockRayTraceResult","base" to "net.minecraft.util.math.RayTraceResult",
                "pos" to "net.minecraft.util.math.BlockPos","vec" to "net.minecraft.util.math.vector.Vector3d","direction" to "net.minecraft.util.Direction")
            val newNames=mapOf("hit" to "net.minecraft.world.phys.BlockHitResult","base" to "net.minecraft.world.phys.HitResult",
                "pos" to "net.minecraft.core.BlockPos","vec" to "net.minecraft.world.phys.Vec3","direction" to "net.minecraft.core.Direction")
            val names=if(old)oldNames else newNames
            val types=names.mapValues { requireNotNull(task.elements.getTypeElement(it.value)) }
            val hit=types.getValue("hit")
            val base=types.getValue("base")
            val kind=requireNotNull(task.elements.getTypeElement(names.getValue("base")+".Type"))
            val coord=requireNotNull(task.elements.getTypeElement(if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"))
            val jEnum=requireNotNull(task.elements.getTypeElement("java.lang.Enum"))
            val moved=types.values.toSet()+kind
            require((moved+coord+jEnum).all { tr.getPath(it)==null })
            val destinations=names.map { (k,v) -> v to newNames.getValue(k) }.toMap()+
                (kind.qualifiedName.toString() to newNames.getValue("base")+".Type")
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                data class Known(val nodes: List<Tree>, val edits: List<Edit>, val shape: String)
                fun qualify(tree:Tree, from:String):Known? {
                    val r=span(tree) ?:return null
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return null
                    val to=destinations.getValue(from)
                    return Known(listOf(tree),if(old)listOf(Edit(r.first,r.last+1,to))else emptyList(),"")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    return m.takeIf { it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs &&
                        it.typeParameters.isEmpty() && tr.getPath(it)==null }
                }
                fun same(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(m,e.asType())
                fun unwrap(p:TreePath):TreePath {
                    var r=p
                    while(r.leaf is ParenthesizedTree)r=TreePath(r,(r.leaf as ParenthesizedTree).expression)
                    return r
                }
                fun rename(s:MemberSelectTree, target:String):List<Edit>? {
                    if(!old || s.identifier.contentEquals(target))return emptyList()
                    val r=span(s) ?:return null
                    val n=s.identifier.toString();val i=r.last+1-n.length
                    if(i<r.first || f.text.substring(i,r.last+1)!=n)return null
                    return listOf(Edit(i,r.last+1,target))
                }
                fun make(p0:TreePath,role:String,kinds:List<TypeKind>):Known? {
                    val p=unwrap(p0);val t=p.leaf as? NewClassTree ?:return null
                    val m=executable(p,types.getValue(role)) ?:return null
                    if(m.kind!=ElementKind.CONSTRUCTOR || m.parameters.map { it.asType().kind }!=kinds ||
                        t.classBody!=null || t.enclosingExpression!=null || t.arguments.size!=kinds.size ||
                        t.typeArguments.isNotEmpty() || t.arguments.map { tr.getTypeMirror(TreePath(p,it))?.kind }!=kinds)return null
                    val q=qualify(t.identifier,names.getValue(role)) ?:return null
                    return q.copy(shape=role)
                }
                fun direction(p0:TreePath):Known? {
                    val p=unwrap(p0);val s=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    val type=types.getValue("direction")
                    if(e.enclosingElement!=type || e.kind!=ElementKind.ENUM_CONSTANT || !same(e.asType(),type) ||
                        e.simpleName.toString() !in directions || tr.getPath(e)!=null ||
                        tr.getElement(TreePath(p,s.expression))!=type)return null
                    val q=qualify(s.expression,names.getValue("direction")) ?:return null
                    return Known(listOf(s)+q.nodes,q.edits,e.simpleName.toString())
                }
                fun record(p0:TreePath,depth:Int=0):Known? {
                    if(depth>12)return null
                    val p=unwrap(p0)
                    fun components(xs:List<ExpressionTree>,inside:Boolean,form:String):Known? {
                        if(xs.size!=(if(inside)4 else 3) || (inside && tr.getTypeMirror(TreePath(p,xs[3]))?.kind!=TypeKind.BOOLEAN))return null
                        val vec=make(TreePath(p,xs[0]),"vec",List(3){TypeKind.DOUBLE}) ?:return null
                        val dir=direction(TreePath(p,xs[1])) ?:return null
                        val pos=make(TreePath(p,xs[2]),"pos",List(3){TypeKind.INT}) ?:return null
                        return Known(vec.nodes+dir.nodes+pos.nodes,vec.edits+dir.edits+pos.edits,form+":"+dir.shape)
                    }
                    val factory=listOf("vec","direction","pos").map { types.getValue(it).asType() }
                    val tree=p.leaf
                    val m=executable(p,hit) ?:return null
                    if(tree is NewClassTree) {
                        if(m.kind!=ElementKind.CONSTRUCTOR || m.parameters.size!=4 ||
                            !m.parameters.take(3).zip(factory).all { (p,t) -> task.types.isSameType(p.asType(),t) } ||
                            m.parameters.last().asType().kind!=TypeKind.BOOLEAN || tree.classBody!=null ||
                            tree.typeArguments.isNotEmpty() || tree.enclosingExpression!=null)return null
                        val n=components(tree.arguments,true,"hit") ?:return null
                        val q=qualify(tree.identifier,names.getValue("hit")) ?:return null
                        return Known(n.nodes+q.nodes,n.edits+q.edits,n.shape)
                    }
                    val c=tree as? MethodInvocationTree ?:return null
                    val s=c.methodSelect as? MemberSelectTree ?:return null
                    if(c.typeArguments.isNotEmpty() || !same(m.returnType,hit))return null
                    val recv=TreePath(TreePath(p,s),s.expression)
                    if(Modifier.STATIC in m.modifiers) {
                        if(s.identifier.toString() !in (if(old)setOf("createMiss","miss") else setOf("miss")) ||
                            m.parameters.size!=3 || !m.parameters.zip(factory).all { (p,t) -> task.types.isSameType(p.asType(),t) } ||
                            tr.getElement(recv)!=hit)return null
                        val n=components(c.arguments,false,"miss") ?:return null
                        val q=qualify(s.expression,names.getValue("hit")) ?:return null
                        return Known(n.nodes+q.nodes,n.edits+q.edits+(rename(s,"miss") ?:return null),n.shape)
                    }
                    if(c.arguments.size!=1 || m.parameters.size!=1)return null
                    val name=s.identifier.toString()
                    val role=when {
                        name in (if(old)setOf("withFace","withDirection") else setOf("withDirection")) &&
                            same(m.parameters.single().asType(),types.getValue("direction")) ->"direction"
                        name=="withPosition" && same(m.parameters.single().asType(),types.getValue("pos")) ->"pos"
                        else ->return null
                    }
                    val a=record(recv,depth+1) ?:return null
                    val arg=TreePath(p,c.arguments.single())
                    val b=if(role=="direction")direction(arg) else make(arg,"pos",List(3){TypeKind.INT})
                    b ?:return null
                    return Known(a.nodes+b.nodes,a.edits+b.edits+
                        (rename(s,if(role=="direction")"withDirection" else "withPosition") ?:return null),
                        a.shape+":"+role+":"+b.shape)
                }
                fun view(p0:TreePath,role:String):Known? {
                    val p=unwrap(p0);val c=p.leaf as? MethodInvocationTree ?:return null
                    val s=c.methodSelect as? MemberSelectTree ?:return null
                    val m=executable(p,if(role=="vec")base else hit) ?:return null
                    val n=s.identifier.toString()
                    val (possible,dest)=when(role) {
                        "vec" -> (if(old)setOf("getHitVec","getLocation") else setOf("getLocation")) to "getLocation"
                        "pos" -> (if(old)setOf("getPos","getBlockPos") else setOf("getBlockPos")) to "getBlockPos"
                        "direction" -> (if(old)setOf("getFace","getDirection") else setOf("getDirection")) to "getDirection"
                        "kind" -> setOf("getType") to "getType"
                        else -> return null
                    }
                    if(n !in possible || Modifier.STATIC in m.modifiers || m.parameters.isNotEmpty() ||
                        c.typeArguments.isNotEmpty() || c.arguments.isNotEmpty() ||
                        !same(m.returnType,if(role=="kind")kind else types.getValue(role)))return null
                    val a=record(TreePath(TreePath(p,s),s.expression)) ?:return null
                    return a.copy(edits=a.edits+(rename(s,dest) ?:return null),shape=a.shape+"|"+role)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,s:MemberSelectTree):Known? {
                    if(c.arguments.isNotEmpty() || c.typeArguments.isNotEmpty())return null
                    val r=TreePath(TreePath(p,s),s.expression)
                    val n=s.identifier.toString()
                    if(n=="isInside") {
                        val m=executable(p,hit) ?:return null
                        if(Modifier.STATIC in m.modifiers || m.returnType.kind!=TypeKind.BOOLEAN || m.parameters.isNotEmpty())return null
                        return record(r)?.let { it.copy(shape=it.shape+"|inside") }
                    }
                    if(n in setOf("getX","getY","getZ")) {
                        val m=executable(p,coord) ?:return null
                        if(Modifier.STATIC in m.modifiers || m.returnType.kind!=TypeKind.INT || m.parameters.isNotEmpty())return null
                        return view(r,"pos")?.let { it.copy(shape=it.shape+"|"+n) }
                    }
                    if(n=="name") {
                        val m=executable(p,jEnum) ?:return null
                        if(Modifier.STATIC in m.modifiers || m.returnType.toString()!="java.lang.String" || m.parameters.isNotEmpty())return null
                        return (view(r,"kind") ?: view(r,"direction"))?.let { it.copy(shape=it.shape+"|name") }
                    }
                    return null
                }
                fun raw(p:TreePath,s:MemberSelectTree):Known? {
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    if(e.enclosingElement!=types.getValue("vec") || e.kind!=ElementKind.FIELD || tr.getPath(e)!=null ||
                        e.simpleName.toString() !in setOf("x","y","z") || e.asType().kind!=TypeKind.DOUBLE ||
                        Modifier.STATIC in e.modifiers || Modifier.FINAL !in e.modifiers || Modifier.PUBLIC !in e.modifiers)return null
                    return view(TreePath(p,s.expression),"vec")?.let { it.copy(nodes=it.nodes+s,shape=it.shape+"|"+e.simpleName) }
                }
                fun typeConstant(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val s=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    val qualifier=TreePath(p,s.expression)
                    if(e.enclosingElement!=kind || e.kind!=ElementKind.ENUM_CONSTANT || !same(e.asType(),kind) || tr.getPath(e)!=null ||
                        e.simpleName.toString() !in setOf("MISS","BLOCK") || tr.getElement(qualifier)!=kind)return null
                    val r=span(s.expression) ?:return null
                    if(f.text.substring(r) !in setOf(kind.qualifiedName.toString(),names.getValue("base").substringAfterLast('.')+".Type","Type"))return null
                    val nodes=mutableListOf<Tree>(s,s.expression)
                    val q=s.expression as? MemberSelectTree
                    if(q!=null) {
                        if(tr.getElement(TreePath(qualifier,q.expression))!=base)return null
                        nodes.add(q.expression)
                    }
                    val edit=if(old)listOf(Edit(r.first,r.last+1,newNames.getValue("base")+".Type"))else emptyList()
                    return Known(nodes,edit,e.simpleName.toString())
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitBinary(t:BinaryTree,x:Unit) {
                        if(t.kind in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO)) {
                            val left=TreePath(currentPath,t.leftOperand);val right=TreePath(currentPath,t.rightOperand)
                            val a=view(left,"kind");val b=typeConstant(right)
                            val c=view(right,"kind");val d=typeConstant(left)
                            val p=if(a!=null && b!=null)a to b else if(c!=null && d!=null)c to d else null
                            if(p!=null) {
                                val (v,k)=p
                                (v.nodes+k.nodes).forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),v.shape+"|compare:"+t.kind+":"+k.shape+(if(a!=null)"|lhs" else "|rhs"),v.edits+k.edits))
                            }
                        }
                        super.visitBinary(t,x)
                    }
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
                        if(!t.isStatic && old && n in destinations.keys) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && destinations.keys.any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val found=terminal(currentPath,t,s)
                            if(found!=null) {
                                found.nodes.forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),found.shape,found.edits))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        val found=raw(currentPath,t)
                        if(found!=null) {
                            found.nodes.forEach { allowed.add(it) }
                            hits.add(Hit(mark(t),found.shape,found.edits))
                        }
                        val e=tr.getElement(currentPath)
                        if(e is VariableElement && e.enclosingElement==base && e.simpleName.toString() in setOf("subHit","hitInfo")) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in moved || e is VariableElement && e.enclosingElement in moved) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in destinations.keys } ?:
                        scanned.firstOrNull { it.leaf.toString() in names.values }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production fluid-stack-nbt source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production fluid-stack-nbt source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "FluidStack NBT cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected owned hit-result profile and two independently pinned stock SDKs" }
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
                return held("Hit result requires fresh exact native Vec/Pos/Direction inputs and an immediate primitive observation; live rays, escaped records and Forge metadata are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping hit-result source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted hit record did not rebind to exact target construction or scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Owned hit result proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move closed native hit/miss record values without replacing metadata, allocation or world logic",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned hit-result proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-block-hit-record-v1"
        private val directions=setOf("UP","DOWN","NORTH","SOUTH","EAST","WEST")
    }
}
