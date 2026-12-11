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

/** Rebind a known native block orientation, never the independent filter flag. */
internal class Forge1165BlockOrientationPass(private val marker:Path):Pass {
    override val name="Forge typed block orientation"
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
            val names=if(old) beforeNames else afterNames
            val types=names.map { requireNotNull(task.elements.getTypeElement(it)) }
            require(types.all { it.kind==ElementKind.ENUM && tr.getPath(it)==null })
            val (rot,mirror,dir)=types
            fun declared(t:javax.lang.model.type.TypeMirror?) =
                (t as? javax.lang.model.type.DeclaredType)?.asElement()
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
                fun constant(p:TreePath,role:Int):Triple<String,Tree,Edit>? {
                    val sel=p.leaf as? MemberSelectTree ?:return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val receiver=TreePath(p,sel.expression)
                    val s=span(sel.expression)?:return null
                    val sn=sel.identifier.toString()
                    if(v.kind!=ElementKind.ENUM_CONSTANT || v.enclosingElement!=types[role] ||
                        tr.getElement(receiver)!=types[role] || sn !in allowedConstants[role] ||
                        f.text.substring(s) !in setOf(names[role],names[role].substringAfterLast('.')))return null
                    return Triple(sn,sel.expression,Edit(s.first,s.last+1,afterNames[role]))
                }
                fun observed(p:TreePath):Boolean {
                    val sp=p.parentPath?:return false
                    val sel=sp.leaf as? MemberSelectTree ?:return false
                    val inv=sp.parentPath?.leaf as? MethodInvocationTree ?:return false
                    val e=tr.getElement(sp) as? ExecutableElement ?:return false
                    return sel.expression===p.leaf && sel.identifier.contentEquals("name") && inv.methodSelect===sel &&
                        inv.arguments.isEmpty() && inv.typeArguments.isEmpty() && e.parameters.isEmpty() &&
                        (e.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.lang.Enum")==true &&
                        tr.getPath(e.enclosingElement)==null && Modifier.FINAL in e.modifiers &&
                        (declared(e.returnType) as? TypeElement)?.qualifiedName?.contentEquals("java.lang.String")==true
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
                            val rp=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val owner=declared(tr.getTypeMirror(rp))
                            if((owner==rot || owner==mirror) && !s.identifier.contentEquals("name")) {
                                val r=if(owner==rot)0 else 1
                                val left=constant(rp,r)
                                val right=t.arguments.singleOrNull()?.let { constant(TreePath(p,it),2) }
                                val methodName=s.identifier.toString()
                                val end=span(s)?.last?.plus(1)
                                val start=end?.minus(methodName.length)
                                val rename=if(r==1 && methodName=="toRotation" && old) {
                                    if(start!=null && start>=0 && f.text.substring(start,end)==methodName)
                                        Edit(start,end,"getRotation") else null
                                } else null
                                if(e?.enclosingElement==types[r] && Modifier.PUBLIC in e.modifiers &&
                                    Modifier.STATIC !in e.modifiers && t.typeArguments.isEmpty() &&
                                    e.parameters.size==1 && declared(e.parameters.single().asType())==dir &&
                                    declared(e.returnType)==(if(r==0)dir else rot) &&
                                    (if(r==0)methodName=="rotate" else methodName=="getRotation" ||
                                        methodName=="toRotation" && rename!=null) &&
                                    left!=null && right!=null && observed(p)) {
                                    allowed.add(left.second);allowed.add(right.second);allowed.add(s.expression)
                                    allowed.add(t.arguments.single())
                                    hits.add(Hit(mark(t),"$r:${left.first}:${right.first}",
                                        if(old)listOfNotNull(left.third,right.third,rename) else emptyList()))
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
                    if((e in types || e?.kind==ElementKind.ENUM_CONSTANT && e.enclosingElement in types) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production block-orientation source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production block-orientation source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Block-orientation cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected block-orientation profile and two independently pinned stock SDKs" }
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
                return held("Orientation rule requires exact stock enum constants and a closed enum name observation; open block-state or integer-overload uses are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping block-orientation source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted block orientation did not rebind to the same native constants and enum name observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Block-orientation proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind native direction rotation or mirror rotation with a closed enum name result",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed block-orientation proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-block-orientation-v1"
        private val beforeNames=listOf("net.minecraft.util.Rotation","net.minecraft.util.Mirror","net.minecraft.util.Direction")
        private val afterNames=listOf("net.minecraft.world.level.block.Rotation","net.minecraft.world.level.block.Mirror","net.minecraft.core.Direction")
        private val allowedConstants=listOf(
            setOf("NONE","CLOCKWISE_90","CLOCKWISE_180","COUNTERCLOCKWISE_90"),
            setOf("NONE","LEFT_RIGHT","FRONT_BACK"),
            setOf("NORTH","SOUTH","EAST","WEST","UP","DOWN")
        )
    }
}
