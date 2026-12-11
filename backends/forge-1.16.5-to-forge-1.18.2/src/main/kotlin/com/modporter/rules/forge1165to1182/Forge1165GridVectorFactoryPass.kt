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

/** Preserve each stock integer grid projection without exchanging corners and centers. */
internal class Forge1165GridVectorFactoryPass(private val marker:Path):Pass {
    override val name="Forge typed native grid vector factories"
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
            val vName=if(old)"net.minecraft.util.math.vector.Vector3d" else destVec
            val iName=if(old)"net.minecraft.util.math.vector.Vector3i" else destGrid
            val bName=if(old)"net.minecraft.util.math.BlockPos" else destBlock
            val dName=if(old)"net.minecraft.util.Direction" else destDir
            val vec=requireNotNull(task.elements.getTypeElement(vName))
            val grid=requireNotNull(task.elements.getTypeElement(iName))
            val block=requireNotNull(task.elements.getTypeElement(bName))
            val dir=requireNotNull(task.elements.getTypeElement(dName))
            val roles=setOf(vec,grid,block,dir)
            require(roles.all { tr.getPath(it)==null } && dir.kind==ElementKind.ENUM &&
                task.types.isSameType(block.superclass,grid.asType()))
            val directionMethod=if(dir.enclosedElements.any { it.simpleName.contentEquals("getDirectionVec") }) "getDirectionVec" else "getNormal"
            val axes=if(vec.enclosedElements.any { it.simpleName.contentEquals("getX") })legacyAxes else targetAxes
            val names=if(old)factories+mapOf("copy" to "atLowerCornerOf","copyCentered" to "atCenterOf") else factories
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val kind:String,val nodes:List<Tree>,val edits:List<Edit>)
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
                fun namesOf(t:TypeElement)=setOf(t.qualifiedName.toString(),t.simpleName.toString())
                fun edit(t:Tree,oldSpelling:Set<String>,replacement:String):Edit?=range(t)?.let {
                    if(f.text.substring(it) in oldSpelling)Edit(it.first,it.last+1,replacement)else null
                }
                fun token(t:MemberSelectTree,before:String,replacement:String):Edit? {
                    val r=range(t) ?:return null
                    return if(f.text.substring(r).endsWith("."+before))Edit(r.last+1-before.length,r.last+1,replacement)else null
                }
                fun input(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree
                    if(c!=null) {
                        val e=tr.getElement(p) as? ExecutableElement ?:return null
                        val owner=e.enclosingElement as? TypeElement ?:return null
                        if(owner !in setOf(block,grid)||e.kind!=ElementKind.CONSTRUCTOR||Modifier.PUBLIC !in e.modifiers||
                            e.parameters.map { it.asType().kind }!=List(3){TypeKind.INT}||c.arguments.size!=3||
                            c.classBody!=null||c.enclosingExpression!=null||c.typeArguments.isNotEmpty()||
                            !c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind in integers })return null
                        val rename=edit(c.identifier,namesOf(owner),if(owner==grid)destGrid else destBlock) ?:return null
                        return Fact(if(owner==grid)"fresh-grid" else "fresh-block",listOf(c.identifier),listOf(rename))
                    }
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val normal=tr.getElement(sp) as? ExecutableElement ?:return null
                    val d=s.expression as? MemberSelectTree ?:return null
                    val dp=TreePath(sp,d)
                    val de=tr.getElement(dp) as? VariableElement ?:return null
                    if(normal.enclosingElement!=dir || !normal.simpleName.contentEquals(directionMethod) ||
                        !s.identifier.contentEquals(directionMethod) || Modifier.PUBLIC !in normal.modifiers ||
                        Modifier.STATIC in normal.modifiers || normal.parameters.isNotEmpty() ||
                        !task.types.isSameType(normal.returnType,grid.asType()) || t.arguments.isNotEmpty() ||
                        t.typeArguments.isNotEmpty() || de.kind!=ElementKind.ENUM_CONSTANT ||
                        de.enclosingElement!=dir || tr.getElement(TreePath(dp,d.expression))!=dir ||
                        d.identifier.toString() !in directions)return null
                    val owner=edit(d.expression,namesOf(dir),destDir) ?:return null
                    val name=token(s,directionMethod,"getNormal") ?:return null
                    return Fact("normal:${d.identifier}",listOf(d,d.expression),listOf(owner,name))
                }
                fun scalar(p:TreePath):Fact? {
                    val up=whole(p).parentPath ?:return null
                    val s=up.leaf as? MemberSelectTree ?:return null
                    if(s.expression!==whole(p).leaf)return null
                    val e=tr.getElement(up) ?:return null
                    if(e.enclosingElement!=vec || !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) ||
                        Modifier.STATIC in e.modifiers)return null
                    if(e is VariableElement && e.kind==ElementKind.FIELD && e.asType().kind==TypeKind.DOUBLE &&
                        s.identifier.toString() in targetAxes.keys)
                        return Fact("field:${s.identifier}",listOf(s),emptyList())
                    val m=up.parentPath?.leaf as? MethodInvocationTree ?:return null
                    val method=e as? ExecutableElement ?:return null
                    val axis=axes[method.simpleName.toString()] ?:return null
                    if(m.methodSelect!==s || !s.identifier.contentEquals(method.simpleName) || method.parameters.isNotEmpty() ||
                        method.returnType.kind!=TypeKind.DOUBLE || m.arguments.isNotEmpty() || m.typeArguments.isNotEmpty())return null
                    val rename=token(s,method.simpleName.toString(),axis) ?:return null
                    return Fact("method:$axis",emptyList(),listOf(rename))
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
                        if(!t.isStatic && old && n in setOf(vName,iName,bName,dName)) {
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
                            if(tr.getElement(q)==vec || e?.enclosingElement==vec && Modifier.STATIC in e.modifiers) {
                                val name=names[e?.simpleName?.toString()]
                                val i=if(t.arguments.size==1)input(TreePath(p,t.arguments.single()))else null
                                val o=scalar(p)
                                val r=range(s)
                                if(tr.getElement(q)==vec && e?.enclosingElement==vec && name!=null &&
                                    s.identifier.contentEquals(e.simpleName) && e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    e.parameters.singleOrNull()?.asType()?.let { task.types.isSameType(it,grid.asType()) }==true &&
                                    task.types.isSameType(e.returnType,vec.asType()) && t.typeArguments.isEmpty() &&
                                    r!=null && f.text.substring(r) in namesOf(vec).map { "$it.${s.identifier}" } &&
                                    i!=null && o!=null) {
                                    allowed.add(s.expression);allowed.addAll(i.nodes);allowed.addAll(o.nodes)
                                    hits.add(Hit(mark(t),"$name:${i.kind}:${o.kind}",if(old)listOf(Edit(r.first,r.last+1,"$destVec.$name"))+i.edits+o.edits else emptyList()))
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
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in roles || e is VariableElement && e.enclosingElement in roles) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(vName,iName,bName,dName) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production grid-vector-factory source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production grid-vector-factory source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Grid-vector-factory cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected grid-vector-factory profile and two independently pinned stock SDKs" }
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
                return held("Grid vector factories require exact fresh stock grid or fixed stock direction normal and immediate scalar reads; bottom center and open receivers are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping grid-vector-factory source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted projection did not bind the same native corner/center factory and scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Grid-vector-factory proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind closed native lower-corner or center vector initialization and scalar observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed grid-vector-factory proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-grid-vector-factory-v1"
        private const val destVec="net.minecraft.world.phys.Vec3"
        private const val destGrid="net.minecraft.core.Vec3i"
        private const val destBlock="net.minecraft.core.BlockPos"
        private const val destDir="net.minecraft.core.Direction"
        private val integers=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val directions=setOf("NORTH","SOUTH","WEST","EAST","UP","DOWN")
        private val factories=mapOf("atCenterOf" to "atCenterOf","atLowerCornerOf" to "atLowerCornerOf")
        private val legacyAxes=mapOf("getX" to "x","getY" to "y","getZ" to "z")
        private val targetAxes=mapOf("x" to "x","y" to "y","z" to "z")
    }
}
