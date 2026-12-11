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

/** Rebind pinned native static math contracts without changing argument order or overload. */
internal class Forge1165PlainFloatLerpPass(private val marker:Path, private val exactIntClamp:Boolean=false,
    private val exactFloatingClamp:Boolean=false, private val exactFloatWrap:Boolean=false):Pass {
    init { require(listOf(exactIntClamp,exactFloatingClamp,exactFloatWrap).count { it } <= 1) }
    private val clampMode = exactIntClamp || exactFloatingClamp
    private val rule = when {
        exactFloatWrap -> floatWrapProfile
        exactIntClamp -> intClampProfile
        exactFloatingClamp -> floatingClampProfile
        else -> profile
    }
    private val method = when { exactFloatWrap -> "wrapDegrees"; clampMode -> "clamp"; else -> "lerp" }
    private val arity = if (exactFloatWrap) 1 else 3
    override val name=when {
        exactFloatWrap -> "Forge typed native float angle wrapping"
        exactIntClamp -> "Forge typed native exact int clamp"
        exactFloatingClamp -> "Forge typed native exact floating clamp"
        else -> "Forge typed plain float lerp"
    }
    private fun acceptedKind(kind: TypeKind?) = when {
        exactIntClamp -> kind == TypeKind.INT
        exactFloatingClamp -> kind == TypeKind.FLOAT || kind == TypeKind.DOUBLE
        else -> kind == TypeKind.FLOAT
    }
    private fun signature(kind: TypeKind): String {
        val c = when (kind) {
            TypeKind.INT -> 'I'
            TypeKind.FLOAT -> 'F'
            TypeKind.DOUBLE -> 'D'
            else -> error("Unexpected math primitive")
        }
        return "$method(${c.toString().repeat(arity)})$c"
    }
    override val order=99
    override val registeredRuleIds=setOf(rule)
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
            val owner=if(old)oldType else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            require(native.kind==ElementKind.CLASS && tr.getPath(native)==null)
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
                fun mark(t:Tree)=ex.match(rule,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun bounded(p:TreePath,depth:Int=0):Boolean {
                    if(depth>=32)return false
                    val kind=tr.getTypeMirror(p)?.kind ?:return false
                    if(kind in smallIntegral)return true
                    if(kind!=TypeKind.FLOAT)return false
                    fun number(v:Any?):Boolean {
                        val x=(v as? Float)?.let { kotlin.math.abs(it) } ?:return false
                        // Bound the full intermediate calculation away from overflow and nonzero subnormal results;
                        // signed zero itself is allowed and the original expression remains untouched.
                        return x==0f || x in 1.0E-12f..1.0E12f
                    }
                    return when(val t=p.leaf) {
                        is LiteralTree -> number(t.value)
                        is IdentifierTree -> number((tr.getElement(p) as? VariableElement)?.constantValue)
                        is ParenthesizedTree -> bounded(TreePath(p,t.expression),depth+1)
                        is UnaryTree -> t.kind in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS) &&
                            bounded(TreePath(p,t.expression),depth+1)
                        is TypeCastTree -> bounded(TreePath(p,t.expression),depth+1)
                        else -> false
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
                        if(!t.isStatic && old && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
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
                                val r=span(s.expression)
                                val kind=e?.returnType?.kind
                                if(e?.enclosingElement==native && r!=null && tr.getElement(q)==native &&
                                    f.text.substring(r) in setOf(owner,owner.substringAfterLast('.')) &&
                                    s.identifier.contentEquals(method) && e.simpleName.contentEquals(method) &&
                                    e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    kind != null && acceptedKind(kind) && e.parameters.map { it.asType().kind }==List(arity) { kind } && t.typeArguments.isEmpty() &&
                                    t.arguments.size==arity && t.arguments.all { arg ->
                                        val path=TreePath(p,arg)
                                        val argKind=tr.getTypeMirror(path)?.kind
                                        when {
                                            exactFloatWrap -> argKind==TypeKind.FLOAT
                                            exactIntClamp -> argKind in smallIntegral
                                            exactFloatingClamp -> argKind in smallIntegral ||
                                                argKind==TypeKind.LONG || argKind==TypeKind.FLOAT ||
                                                (argKind==TypeKind.DOUBLE && kind==TypeKind.DOUBLE)
                                            else -> bounded(path)
                                        }
                                    }) {
                                    allowed.add(s.expression)
                                    hits.add(Hit(mark(t),signature(kind),if(old)listOf(Edit(r.first,r.last+1,targetType))else emptyList()))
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
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production plain-float-lerp source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production plain-float-lerp source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Plain-float-lerp cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==rule) { "Expected $rule and two independently pinned stock SDKs" }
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
                return held(when {
                    exactFloatWrap -> "Float angle wrapping requires native (F)F and one exact primitive float operand"
                    exactIntClamp -> "Exact int clamp requires primitive operands and complete native (III)I binding; other overloads and native-owner references remain untouched"
                    exactFloatingClamp -> "Exact floating clamp requires primitive operands and complete native (FFF)F or (DDD)D binding; other overloads and native-owner references remain untouched"
                    else -> "Plain float lerp requires bounded operands and the exact native (FFF)F overload; open float state, clamped lerp, rotation lerp and double overloads are not moved"
                })
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping plain-float-lerp source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held(when {
                    exactFloatWrap -> "Emitted float angle wrap did not rebind to native (F)F"
                    exactIntClamp -> "Emitted int clamp did not rebind to native (III)I"
                    exactFloatingClamp -> "Emitted floating clamp did not rebind to the same native (FFF)F or (DDD)D overload"
                    else -> "Emitted plain float lerp did not rebind to the same bounded (FFF)F overload"
                })
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Plain-float-lerp proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact native ${a.getValue(it.path).hits.mapNotNull { h -> h.constant }.distinct().joinToString()} without changing argument evaluation",it.before,it.after,Confidence.HIGH,rule)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed plain-float-lerp proof failed"))
        }
    }

    companion object {
        const val floatWrapProfile="forge-native-java-exact-float-wrap-v1"
        const val floatingClampProfile="forge-native-java-exact-floating-clamp-v1"
        const val intClampProfile="forge-native-java-exact-int-clamp-v1"
        const val profile="forge-native-java-plain-float-lerp-v1"
        private const val oldType="net.minecraft.util.math.MathHelper"
        private const val targetType="net.minecraft.util.Mth"
        private val smallIntegral=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
    }
}
