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

/** Rebind freshly constructed native literal text without changing styles or exposing components. */
internal class Forge1165LiteralComponentPass(private val marker:Path):Pass {
    override val name="Forge typed literal text component"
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




    private fun check(sources:List<Snapshot>,sdk:Path,brigadier:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk,brigadier))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val component=if(old)"net.minecraft.util.text.ITextComponent" else "net.minecraft.network.chat.Component"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val base=requireNotNull(task.elements.getTypeElement(component))
            val string=requireNotNull(task.elements.getTypeElement("java.lang.String"))
            require(native.kind==ElementKind.CLASS && base.kind==ElementKind.INTERFACE &&
                listOf(native,base,string).all { tr.getPath(it)==null })
            fun declared(t:javax.lang.model.type.TypeMirror?) =
                (t as? javax.lang.model.type.DeclaredType)?.asElement()
            fun unwrap(path:TreePath):TreePath {
                var p=path
                while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                return p
            }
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
                fun pureStringValue(path:TreePath,depth:Int=0):Boolean {
                    if(depth>=32)return false
                    val p=unwrap(path)
                    if(declared(tr.getTypeMirror(p))!=string)return false
                    return when(val t=p.leaf) {
                        is LiteralTree -> t.value is String
                        is IdentifierTree -> (tr.getElement(p) as? VariableElement)?.constantValue is String
                        is BinaryTree -> t.kind==Tree.Kind.PLUS && listOf(t.leftOperand,t.rightOperand).all {
                            val child=unwrap(TreePath(p,it))
                            val ty=tr.getTypeMirror(child)?:return false
                            // Java concat produces nonnull String without any user-defined object-toString conversion.
                            if(child.leaf is BinaryTree && (child.leaf as BinaryTree).kind==Tree.Kind.PLUS && declared(ty)==string)
                                pureStringValue(child,depth+1)
                            else ty.kind.isPrimitive || ty.kind==TypeKind.NULL || declared(ty)==string
                        }
                        else -> false
                    }
                }
                fun exactNew(p:TreePath):Pair<Tree,Edit>? {
                    val n=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    val r=span(n.identifier)?:return null
                    if(e.enclosingElement!=native || e.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers ||
                        e.parameters.size!=1 || declared(e.parameters.single().asType())!=string ||
                        tr.getElement(TreePath(p,n.identifier))!=native || n.enclosingExpression!=null ||
                        n.typeArguments.isNotEmpty() || n.classBody!=null || n.arguments.size!=1 ||
                        !pureStringValue(TreePath(p,n.arguments.single())) ||
                        f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return n.identifier to Edit(r.first,r.last+1,targetType)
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
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList()));blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val recv=unwrap(TreePath(sp,s.expression))
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(e?.enclosingElement==native || declared(tr.getTypeMirror(recv))==native) {
                                val fresh=exactNew(recv)
                                val name=s.identifier.toString()
                                val last=span(s)?.last?.plus(1)
                                val first=last?.minus(name.length)
                                val next=when(name) {
                                    "getText" -> "getText".takeIf { e?.enclosingElement==native }
                                    "getContents" -> "getContents".takeIf { e?.enclosingElement==native }
                                    "getUnformattedComponentText" -> "getContents".takeIf { old && e?.enclosingElement==native }
                                    "getString" -> "getString".takeIf { e?.enclosingElement==base && Modifier.DEFAULT in e.modifiers }
                                    else -> null
                                }
                                if(fresh!=null && next!=null && e!=null && Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers &&
                                    t.arguments.isEmpty() && t.typeArguments.isEmpty() && e.parameters.isEmpty() && declared(e.returnType)==string &&
                                    first!=null && first>=0 && f.text.substring(first,last)==name) {
                                    allowed.add(fresh.first)
                                    hits.add(Hit(mark(t),next,if(old)listOf(fresh.second)+
                                        if(next!=name)listOf(Edit(first,last,next))else emptyList() else emptyList()))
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
                    val alt=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(alt!=null) { blocked=true;hits.add(Hit(mark(alt),null,emptyList())) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production literal-component source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production literal-component source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Literal-component cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==5 && parts[0]==profile) { "Expected literal-component profile, two independently pinned stock SDKs and both native Brigadier libraries" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val oldBrigadier=Path.of(parts[3]); val newBrigadier=Path.of(parts[4])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeComponentInputs(old,new,oldBrigadier,newBrigadier)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,oldBrigadier,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Literal text requires a fresh exact native constructor, an independently nonnull String, and immediate unstyled scalar observation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping literal-component source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,newBrigadier,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted literal component did not rebind to the same native constructor and scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Literal-component proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind fresh native literal text and its selected scalar observation without changing style or argument evaluation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed literal-component proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-literal-component-v1"
        private const val oldType="net.minecraft.util.text.StringTextComponent"
        private const val targetType="net.minecraft.network.chat.TextComponent"
    }
}
