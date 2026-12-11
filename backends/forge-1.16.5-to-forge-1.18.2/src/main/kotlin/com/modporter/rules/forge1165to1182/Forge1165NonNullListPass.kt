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
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Migrate the native dynamically sized list only when its collection identity stays closed. */
internal class Forge1165NonNullListPass(private val marker: Path) : Pass {
    override val name = "Forge typed closed non-null list"
    override val order = 99
    override val registeredRuleIds = setOf(profile)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val start:Int,val end:Int,val replacement:String)
    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object : SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Origin(val symbol:VariableElement,val container:ClassTree,val method:MethodTree?,val elementType:String,val edits:List<Edit>) {
        val uses=mutableListOf<String>()
        var escaped=false
    }
    private data class Hit(val match:RuleExecution.Match,val origin:Origin?)
    private data class FileResult(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private fun qn(t:javax.lang.model.type.TypeMirror?):String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()
    private fun up(p:TreePath)=generateSequence(p) { it.parentPath }.map { it.leaf }

    private fun check(source:List<Snapshot>,sdk:Path,old:Boolean,exec:RuleExecution):Pair<Map<Path,FileResult>,Boolean> {
        val jdk=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Native list needs a full JDK" }
        val ds=DiagnosticCollector<JavaFileObject>()
        jdk.getStandardFileManager(ds,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val byUri=source.associateBy { it.file.toUri() }
            val jt=jdk.getTask(null,fm,ds,listOf("-proc:none","--release",if(old) "8" else "17"),null,
                source.map { it.asInput() }) as JavacTask
            val units=jt.parse().toList()
            jt.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val tr=Trees.instance(jt)
            val owner=if(old) oldType else targetType
            val spellings=setOf("NonNullList",owner)
            val result=linkedMapOf<Path,FileResult>()
            for(u in units) {
                val f=byUri.getValue(u.sourceFile.toUri())
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val pos=tr.sourcePositions
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") ||
                    it=="java" || it.startsWith("java.") } == true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun change(t:Tree,allowed:Set<String>,dest:String):Edit?=span(t)?.let {
                    if(f.text.substring(it) in allowed) Edit(it.first,it.last+1,dest) else null
                }
                if(old) for(i in u.imports.filter { !it.isStatic && it.qualifiedIdentifier.toString()==owner }) {
                    val r=span(i)
                    if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;"))) blocked=true
                    else imports.add(Edit(r.first,r.last+1,""))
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
                        if(!t.isStatic && t.qualifiedIdentifier.toString().substringAfterLast('.')=="net")blocked=true
                        super.visitImport(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val path=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        val name=s?.identifier?.toString() ?: (t.methodSelect as? IdentifierTree)?.name?.toString()
                        val m=tr.getElement(path) as? ExecutableElement
                        val native=m?.enclosingElement as? TypeElement
                        val bound=native?.qualifiedName?.toString()==owner
                        if (native?.qualifiedName?.toString()=="java.lang.Class" &&
                            name in setOf("getDeclaredField","getDeclaredFields","getField","getFields")) blocked=true
                        if (native?.qualifiedName?.toString()=="java.lang.invoke.MethodHandles.Lookup" &&
                            name in setOf("findGetter","findSetter","findVarHandle","unreflectGetter","unreflectSetter","unreflectVarHandle")) blocked=true
                        if(name in factories && (bound || s?.expression?.toString() in spellings)) {
                            val line=u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt()
                            val match=exec.match(profile,f.file,line)
                            fun origin():Origin? {
                                if(!bound || native==null || m==null || s==null || name!="create" ||
                                    tr.getPath(m)!=null || tr.getPath(native)!=null ||
                                    !m.modifiers.containsAll(setOf(Modifier.STATIC,Modifier.PUBLIC)) ||
                                    m.parameters.isNotEmpty() || m.typeParameters.size!=1 ||
                                    t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty()) return null
                                val r=m.returnType as? DeclaredType ?: return null
                                if(qn(r)!=owner || r.typeArguments.singleOrNull()?.kind!=TypeKind.TYPEVAR ||
                                    tr.getElement(TreePath(TreePath(path,s),s.expression))!=native) return null
                                val parent=path.parentPath ?: return null
                                val decl=parent.leaf as? VariableTree ?: return null
                                val ident=tr.getElement(parent) as? VariableElement ?: return null
                                val generic=ident.asType() as? DeclaredType ?: return null
                                val arg=generic.typeArguments.singleOrNull() ?: return null
                                val declaredType=decl.type as? ParameterizedTypeTree ?: return null
                                if(decl.initializer!==t || qn(generic)!=owner || arg.kind!=TypeKind.DECLARED ||
                                    declaredType.typeArguments.size!=1) return null
                                val cls=up(path).filterIsInstance<ClassTree>().firstOrNull() ?: return null
                                val method=when(ident.kind) {
                                    ElementKind.FIELD -> {
                                        val serial=jt.elements.getTypeElement("java.io.Serializable")
                                    val parentType=ident.enclosingElement as? TypeElement ?:return null
                                    if (serial!=null && jt.types.isAssignable(parentType.asType(),serial.asType())) return null
                                    if (decl.modifiers.annotations.isNotEmpty()) return null
                                    if(!ident.modifiers.containsAll(setOf(Modifier.PRIVATE,Modifier.FINAL)) ||
                                            Modifier.STATIC in ident.modifiers || parent.parentPath?.leaf!==cls) return null
                                        null
                                    }
                                    ElementKind.LOCAL_VARIABLE -> up(path).filterIsInstance<MethodTree>().firstOrNull() ?:return null
                                    else -> return null
                                }
                                val edit=if (!old) emptyList() else listOf(
                                    change(declaredType.type,spellings,targetType) ?:return null,
                                    change(s.expression,spellings,targetType) ?:return null,
                                )
                                return Origin(ident,cls,method,arg.toString(),edit)
                            }
                            hits.add(Hit(match,origin()))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                val locals=hits.mapNotNull { h->h.origin?.let { it.symbol to it } }.toMap()
                if(locals.isNotEmpty()) object:TreePathScanner<Unit,Unit>() {
                    fun read(p:TreePath,isThis:Boolean) {
                        val origin=locals[tr.getElement(p)] ?: return
                        fun no(){origin.escaped=true}
                        if(!isThis || up(p).filterIsInstance<ClassTree>().firstOrNull()!==origin.container) return no()
                        origin.method?.let { enclosing ->
                            if(up(p).takeWhile { it!==enclosing }.any { it is LambdaExpressionTree || it is ClassTree || it is MethodTree }) return no()
                        }
                        val parent=p.parentPath ?:return no()
                        val loop=parent.leaf as? EnhancedForLoopTree
                        if(loop?.expression===p.leaf) {
                            val t=tr.getTypeMirror(TreePath(TreePath(parent,loop.variable),loop.variable.type))
                            if(t?.toString()==origin.elementType) origin.uses.add("for") else no()
                            return
                        }
                        val s=parent.leaf as? MemberSelectTree ?:return no()
                        val callPath=parent.parentPath ?:return no()
                        val call=callPath.leaf as? MethodInvocationTree ?:return no()
                        val m=tr.getElement(callPath) as? ExecutableElement ?:return no()
                        val own=m.enclosingElement as? TypeElement ?:return no()
                        if(s.expression!==p.leaf || call.methodSelect!==s || call.typeArguments.isNotEmpty() ||
                            tr.getPath(m)!=null || tr.getPath(own)!=null || Modifier.PUBLIC !in m.modifiers ||
                            Modifier.STATIC in m.modifiers) return no()
                        when {
                            own.qualifiedName.contentEquals("java.util.AbstractList") && m.simpleName.contentEquals("add") &&
                                m.returnType.kind==TypeKind.BOOLEAN && m.parameters.singleOrNull()?.asType()?.kind==TypeKind.TYPEVAR &&
                                call.arguments.size==1 -> origin.uses.add("append")
                            own.qualifiedName.contentEquals(owner) && m.simpleName.contentEquals("size") &&
                                m.returnType.kind==TypeKind.INT && m.parameters.isEmpty() && call.arguments.isEmpty() -> origin.uses.add("size")
                            else -> no()
                        }
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        read(currentPath,true)
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        read(currentPath,(t.expression as? IdentifierTree)?.name?.contentEquals("this")==true)
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                result[f.file]=FileResult(hits,imports,blocked)
            }
            return result to ds.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production list source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production list source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "List cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }



    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected list profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.match.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.origin?.let { o->o.escaped || o.uses.isEmpty() }!=false })
                return held("NonNullList requires native dynamic create(), a closed private final field or local, and only genuine add, size or direct foreach")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { requireNotNull(it.origin).edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping list source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.origin?.escaped!=false } } ||
                a.any { (p,u) -> u.hits.map { h -> h.origin?.let { o->o.elementType to o.uses.toList() } } !=
                    b.getValue(p).hits.map { h -> h.origin?.let { o->o.elementType to o.uses.toList() } } })
                return held("Native list factory or closed consumer did not rebind to target; no source was rewritten")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "List input drift after proof"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Remap closed dynamic native NonNullList",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed native list proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-closed-nonnull-list-v1"
        private const val oldType="net.minecraft.util.NonNullList"
        private const val targetType="net.minecraft.core.NonNullList"
        private val factories=setOf("create","withSize","from","of","createWithCapacity")
    }
}
