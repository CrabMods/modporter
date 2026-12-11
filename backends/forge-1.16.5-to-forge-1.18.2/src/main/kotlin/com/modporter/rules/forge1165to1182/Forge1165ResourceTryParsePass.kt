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

/** Preserve stock ResourceLocation acceptance without promoting invalid plain strings to IDs. */
internal class Forge1165ResourceTryParsePass(private val marker:Path):Pass {
    override val name="Forge typed native resource ID parse predicate"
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
            val owner=if(old)"net.minecraft.util.ResourceLocation" else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val str=requireNotNull(task.elements.getTypeElement("java.lang.String"))
            require(tr.getPath(native)==null && tr.getPath(str)==null && native.kind==ElementKind.CLASS)
            val name=if(native.enclosedElements.any { it.simpleName.contentEquals("tryCreate") })"tryCreate" else "tryParse"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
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
                fun isString(p:TreePath)=tr.getTypeMirror(p)?.let { task.types.isSameType(it,str.asType()) }==true
                fun variable(p:TreePath):VariableElement? {
                    val q=unwrap(p)
                    if(q.leaf !is IdentifierTree)return null
                    return (tr.getElement(q) as? VariableElement)?.takeIf {
                        it.kind in setOf(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER)
                    }
                }
                fun predicate(p:TreePath):TreePath? {
                    val up=whole(p).parentPath ?:return null
                    val t=up.leaf as? BinaryTree ?:return null
                    if(t.kind !in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO))return null
                    val l=unwrap(TreePath(up,t.leftOperand)).leaf
                    val r=unwrap(TreePath(up,t.rightOperand)).leaf
                    return up.takeIf { (l===p.leaf && r.kind==Tree.Kind.NULL_LITERAL) ||
                        (r===p.leaf && l.kind==Tree.Kind.NULL_LITERAL) }
                }
                fun nonnull(source:TreePath,observation:TreePath):String? {
                    val p=unwrap(source)
                    if(!isString(p))return null
                    when(val l=p.leaf) {
                        is LiteralTree -> if(l.value is String)return "literal"
                        is IdentifierTree -> if((tr.getElement(p) as? VariableElement)?.constantValue is String)return "constant"
                    }
                    val cast=p.leaf as? TypeCastTree ?:return null
                    if(tr.getElement(TreePath(p,cast.type))!=str)return null
                    val v=variable(TreePath(p,cast.expression)) ?:return null
                    val wholeObs=whole(observation)
                    val branch=wholeObs.parentPath ?:return null
                    val and=branch.leaf as? BinaryTree ?:return null
                    if(and.kind!=Tree.Kind.CONDITIONAL_AND || and.rightOperand!==wholeObs.leaf)return null
                    val left=unwrap(TreePath(branch,and.leftOperand))
                    val guard=left.leaf as? InstanceOfTree ?:return null
                    if(guard.pattern!=null || guard.type==null || tr.getElement(TreePath(left,guard.type))!=str ||
                        variable(TreePath(left,guard.expression))!=v)return null
                    return "local-instanceof"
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
                        if(!t.isStatic && old && n==owner) {
                            val r=range(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) {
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
                            if(e?.enclosingElement==native || tr.getElement(q)==native) {
                                val r=range(s)
                                val pred=predicate(p)
                                val proof=if(pred!=null && t.arguments.size==1)nonnull(TreePath(p,t.arguments.single()),pred)else null
                                if(tr.getElement(q)==native && e?.enclosingElement==native && e.simpleName.contentEquals(name) &&
                                    s.identifier.contentEquals(name) && e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    e.parameters.singleOrNull()?.asType()?.let { task.types.isSameType(it,str.asType()) }==true &&
                                    task.types.isSameType(e.returnType,native.asType()) && t.typeArguments.isEmpty() &&
                                    pred!=null && proof!=null && r!=null &&
                                    f.text.substring(r) in setOf("$owner.$name","${owner.substringAfterLast('.')}.$name")) {
                                    allowed.add(s.expression)
                                    hits.add(Hit(mark(t),pred.leaf.kind.name+":"+proof,
                                        if(old)listOf(Edit(r.first,r.last+1,"$targetType.tryParse"))else emptyList()))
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
                    if((e==native || e is VariableElement && e.enclosingElement==native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production resource-try-parse source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production resource-try-parse source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Resource-try-parse cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected resource-try-parse profile and two independently pinned stock SDKs" }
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
                return held("Resource ID try parser requires a null predicate over an exact native parser call, with literal nonnull input or a same-local String instanceof guard")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping resource-try-parse source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted resource ID predicate did not rebind to the same native try parser and input guard")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Resource-try-parse proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind the native resource ID try parser preserving success and invalid-input null",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed resource-try-parse proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-resource-try-parse-v1"
        private const val targetType="net.minecraft.resources.ResourceLocation"
    }
}
