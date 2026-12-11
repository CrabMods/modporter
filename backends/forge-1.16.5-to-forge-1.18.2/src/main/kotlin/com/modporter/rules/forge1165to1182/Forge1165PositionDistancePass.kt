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

/** Keep the distinct stock low-corner and block-center distance overloads. */
internal class Forge1165PositionDistancePass(private val marker:Path):Pass {
    override val name="Forge typed native position distance overloads"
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
            val posClass=if(old)"net.minecraft.util.math.BlockPos" else targetBlock
            val vecClass=if(old)"net.minecraft.util.math.vector.Vector3d" else targetVec
            val vecIntClass=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
            val ifaceClass=if(old)"net.minecraft.dispenser.IPosition" else "net.minecraft.core.Position"
            val posNative=requireNotNull(task.elements.getTypeElement(posClass))
            val vecNative=requireNotNull(task.elements.getTypeElement(vecClass))
            val vecInt=requireNotNull(task.elements.getTypeElement(vecIntClass))
            val iface=requireNotNull(task.elements.getTypeElement(ifaceClass))
            val roles=setOf(posNative,vecNative,vecInt,iface)
            require(roles.all { tr.getPath(it)==null } && posNative.kind==ElementKind.CLASS &&
                vecNative.kind==ElementKind.CLASS && vecInt.kind==ElementKind.CLASS && iface.kind==ElementKind.INTERFACE)
            require(task.types.isSameType(posNative.superclass,vecInt.asType()) &&
                task.types.isSubtype(vecNative.asType(),iface.asType()))
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val node:Tree,val edit:Edit)
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(t:TreePath):TreePath {
                    var p=t
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun fresh(p0:TreePath,native:TypeElement,pinnedName:String,target:String,kind:TypeKind,operands:Set<TypeKind>):Fact? {
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree ?:return null
                    val ctor=tr.getElement(p) as? ExecutableElement ?:return null
                    if(ctor.enclosingElement!=native || ctor.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in ctor.modifiers ||
                        ctor.parameters.map { it.asType().kind }!=List(3){kind} || c.arguments.size!=3 ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                        !c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind in operands })return null
                    val r=span(c.identifier) ?:return null
                    if(f.text.substring(r) !in setOf(pinnedName,pinnedName.substringAfterLast('.')))return null
                    return Fact(c.identifier,Edit(r.first,r.last+1,target))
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
                        if(!t.isStatic && old && n in setOf(posClass,vecClass)) {
                            val r=span(t)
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
                            val rp=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val name=s.identifier.toString()
                            if(name in methodNames && e?.enclosingElement==vecInt) {
                                val kind=if(e.parameters.size!=2 || e.parameters[1].asType().kind!=TypeKind.DOUBLE) null
                                    else if(task.types.isSameType(e.parameters[0].asType(),vecInt.asType())) "corner"
                                    else if(task.types.isSameType(e.parameters[0].asType(),iface.asType())) "center"
                                    else null
                                val newName=if(kind=="center") "closerToCenterThan" else "closerThan"
                                val oldName=if(old && name=="withinDistance") "withinDistance" else "closerThan"
                                val r=span(s)
                                val end=r?.last?.plus(1)
                                val start=end?.minus(name.length)
                                var proper=false
                                if(kind!=null && name==(if(old)oldName else newName) && Modifier.PUBLIC in e.modifiers &&
                                    Modifier.STATIC !in e.modifiers && e.returnType.kind==TypeKind.BOOLEAN &&
                                    t.typeArguments.isEmpty() && t.arguments.size==2 && start!=null && end!=null &&
                                    f.text.substring(start,end)==name && tr.getTypeMirror(TreePath(p,t.arguments[1]))?.kind in numbers) {
                                    val left=fresh(rp,posNative,posClass,targetBlock,TypeKind.INT,integers)
                                    val ap=TreePath(p,t.arguments.first())
                                    val right=if(kind=="corner")fresh(ap,posNative,posClass,targetBlock,TypeKind.INT,integers)
                                        else fresh(ap,vecNative,vecClass,targetVec,TypeKind.DOUBLE,numbers)
                                    if(left!=null && right!=null) {
                                        allowed.add(left.node);allowed.add(right.node)
                                        hits.add(Hit(mark(t),kind,if(old)listOf(left.edit,right.edit,Edit(start,end,newName))else emptyList()))
                                        proper=true
                                    }
                                }
                                if(!proper)hits.add(Hit(mark(t),null,emptyList()))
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
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(posClass,vecClass,vecIntClass,ifaceClass) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production position-distance source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production position-distance source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Position-distance cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected position-distance profile and two independently pinned stock SDKs" }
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
                return held("Position distance requires exact fresh native BlockPos and BlockPos/Vec3, a primitive threshold and the matching low-corner or center overload")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping position-distance source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted distance call did not bind to the same low-corner or center native contract")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Position-distance proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind the distinct native low-corner and center distance overloads",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed position-distance proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-position-distance-v1"
        private const val targetBlock="net.minecraft.core.BlockPos"
        private const val targetVec="net.minecraft.world.phys.Vec3"
        private val integers=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val numbers=integers+setOf(TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
        private val methodNames=setOf("withinDistance","closerThan","closerToCenterThan")
    }
}
