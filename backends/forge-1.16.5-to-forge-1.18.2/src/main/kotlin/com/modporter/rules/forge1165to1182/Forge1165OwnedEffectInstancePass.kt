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
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.LiteralTree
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

/** Rebind fresh owned native effect instances and same-effect merges without moving the entity application boundary. */

internal class Forge1165OwnedEffectInstancePass(private val marker:Path):Pass {
    override val name="Forge typed owned effect instance"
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
            val owner=if(old)oldType else targetType
            val effectsOwner=if(old)"net.minecraft.potion.Effects" else "$effectPackage.MobEffects"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val effects=requireNotNull(task.elements.getTypeElement(effectsOwner))
            val effect=requireNotNull(task.elements.getTypeElement(if(old)"net.minecraft.potion.Effect" else "$effectPackage.MobEffect"))
            require(listOf(native,effects,effect).all { tr.getPath(it)==null })
            val legacy=old && native.enclosedElements.any { it.simpleName.contentEquals("doesShowParticles") }
            val renamed=if(legacy)mcp else emptyMap()
            fun same(t:javax.lang.model.type.TypeMirror?,e:TypeElement)=t!=null && task.types.isSameType(t,e.asType())
            fun exact(t:TreePath,e:TypeElement):ExecutableElement?=(tr.getElement(t) as? ExecutableElement)?.takeIf {
                it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && Modifier.STATIC !in it.modifiers &&
                    it.typeParameters.isEmpty() && !it.isVarArgs && tr.getPath(it)==null
            }
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val positions=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                data class Origin(val method:MethodTree,val effect:String,val id:Int)
                val locals=linkedMapOf<VariableElement,Origin>()
                val used=mutableSetOf<Origin>()
                val updates=mutableMapOf<Origin,Int>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=positions.getStartPosition(u,t);val b=positions.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun bind(t:Tree,from:String,to:String,edits:MutableList<Edit>):Boolean {
                    val r=span(t)?:return false
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return false
                    allowed.add(t)
                    if(old)edits.add(Edit(r.first,r.last+1,to))
                    return true
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(positions.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(p:TreePath):MethodTree? {
                    for(q in generateSequence(p){it.parentPath}) when(val t=q.leaf) {
                        is MethodTree -> return t
                        is LambdaExpressionTree,is ClassTree -> return null
                    }
                    return null
                }
                fun fresh(path:TreePath,edits:MutableList<Edit>):Pair<String,String>? {
                    val c=path.leaf as? NewClassTree ?:return null
                    val ctor=exact(path,native) ?:return null
                    val arity=c.arguments.size
                    if(ctor.kind!=ElementKind.CONSTRUCTOR || c.classBody!=null || c.enclosingExpression!=null ||
                        c.typeArguments.isNotEmpty() || arity !in setOf(2,5,6) || ctor.parameters.size!=arity ||
                        !same(ctor.parameters.first().asType(),effect))return null
                    val kinds=if(arity==2)listOf(TypeKind.INT) else List(2){TypeKind.INT}+List(arity-3){TypeKind.BOOLEAN}
                    if(ctor.parameters.drop(1).map { it.asType().kind }!=kinds ||
                        c.arguments.drop(1).map { tr.getTypeMirror(TreePath(path,it))?.kind }!=kinds)return null
                    val duration=(c.arguments[1] as? LiteralTree)?.value as? Int ?:return null
                    if(duration<0 || arity!=2 && ((c.arguments[2] as? LiteralTree)?.value as? Int)?.let { it in 0..255 }!=true)
                        return null
                    val select=c.arguments.first() as? MemberSelectTree ?:return null
                    val fPath=TreePath(path,select)
                    val field=tr.getElement(fPath) as? VariableElement ?:return null
                    val spelling=field.simpleName.toString()
                    val canonical=if(legacy && spelling=="SLOWNESS")"MOVEMENT_SLOWDOWN" else spelling
                    if(field.enclosingElement!=effects || canonical !in stock || !same(field.asType(),effect) ||
                        !field.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        tr.getElement(TreePath(fPath,select.expression))!=effects ||
                        !bind(c.identifier,owner,targetType,edits) ||
                        !bind(select.expression,effectsOwner,"$effectPackage.MobEffects",edits))return null
                    if(old && spelling!=canonical) {
                        val range=span(select)?:return null
                        if(!f.text.substring(range).endsWith(".$spelling"))return null
                        edits.add(Edit(range.last+1-spelling.length,range.last+1,canonical))
                    }
                    return canonical to "$canonical:$arity"
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(t.isStatic && listOf(owner,effectsOwner).any { n.startsWith("$it.") }) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        if(!t.isStatic && old && n in setOf(owner,effectsOwner)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        val p=currentPath
                        if(t.name.contentEquals("net"))blocked=true
                        val v=tr.getElement(p) as? VariableElement
                        if(same(v?.asType(),native)) {
                            val method=method(p)
                            val edits=mutableListOf<Edit>()
                            val initial=t.initializer?.let { fresh(TreePath(p,it),edits) }
                            if(v==null || v.kind!=ElementKind.LOCAL_VARIABLE || method==null || initial==null ||
                                !bind(t.type,owner,targetType,edits)) {
                                hits.add(Hit(mark(t),null,emptyList()))
                            } else {
                                val o=Origin(method,initial.first,locals.size)
                                locals[v]=o
                                hits.add(Hit(mark(t),"local:${o.id}:${initial.second}",edits))
                            }
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val select=t.methodSelect as? MemberSelectTree
                        if(select!=null) {
                            val sp=TreePath(p,select)
                            val r=TreePath(sp,select.expression)
                            val o=locals[tr.getElement(r)]
                            val actual=tr.getElement(p) as? ExecutableElement
                            if(o!=null || actual?.enclosingElement==native) {
                                val edits=mutableListOf<Edit>()
                                fun observe():String? {
                                    val elem=exact(p,native) ?:return null
                                    if(o==null || select.expression !is IdentifierTree || method(p)!==o.method ||
                                        t.typeArguments.isNotEmpty() || t.arguments.size!=elem.parameters.size)return null
                                    val src=elem.simpleName.toString()
                                    val op=renamed[src]?:src
                                    val mode=when(op) {
                                        "getDuration","getAmplifier","isAmbient","isVisible","showIcon" -> {
                                            val k=if(op in setOf("getDuration","getAmplifier"))TypeKind.INT else TypeKind.BOOLEAN
                                            if(elem.parameters.isNotEmpty() || elem.returnType.kind!=k)return null
                                            op
                                        }
                                        "update" -> {
                                            if(elem.returnType.kind!=TypeKind.BOOLEAN || elem.parameters.size!=1 ||
                                                !same(elem.parameters.single().asType(),native))return null
                                            val arg=fresh(TreePath(p,t.arguments.single()),edits) ?:return null
                                            val statement=p.parentPath ?:return null
                                            if(arg.first!=o.effect || statement.parentPath?.leaf!==o.method.body ||
                                                statement.leaf.kind !in setOf(Tree.Kind.VARIABLE,Tree.Kind.EXPRESSION_STATEMENT,Tree.Kind.RETURN))
                                                return null
                                            val next=updates.getOrDefault(o,0)+1
                                            if(next>2)return null
                                            updates[o]=next
                                            "$op:${arg.second}"
                                        }
                                        else -> return null
                                    }
                                    if(old && src!=op) {
                                        val s=span(select)?:return null
                                        if(!f.text.substring(s).endsWith(".$src"))return null
                                        edits.add(Edit(s.last+1-src.length,s.last+1,op))
                                    }
                                    allowed.add(select.expression)
                                    used.add(o)
                                    return "${o.id}:$mode"
                                }
                                val use=observe()
                                hits.add(Hit(mark(t),use,if(use==null)emptyList() else edits))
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
                if(locals.values.any { it !in used })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in locals || e==native || e==effects || e==effect) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned-effect-instance source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned-effect-instance source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Owned-vanilla-inventory cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected owned-effect-instance profile and two independently pinned stock SDKs" }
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
                return held("Effect migration requires fresh exact stock instances, same-effect inline updates and native scalar observations; entity callbacks, copy/hidden constructors, persistence and dynamic sources stay held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end<=x.start && x.start!=y.start }) { "Overlapping owned effect instance source edits" }
                file.copy(text=edits.fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } != b.getValue(p).hits.map { it.constant } })
                return held("Emitted effect instances did not rebind to the exact same native effect, overload and operation order")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Owned-vanilla-inventory proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind fresh owned native effect instances without changing duration, flags, or the same-effect native merge",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned-effect-instance proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-effect-instance-v1"
        private const val oldType="net.minecraft.potion.EffectInstance"
        private const val targetType="net.minecraft.world.effect.MobEffectInstance"
        private const val effectPackage="net.minecraft.world.effect"
        private val stock=setOf("POISON","BLINDNESS","WATER_BREATHING","MOVEMENT_SLOWDOWN","WEAKNESS")
        private val mcp=mapOf("combine" to "update","doesShowParticles" to "isVisible","isShowIcon" to "showIcon")
    }
}
