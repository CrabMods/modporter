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

/** Move stock ordered game rule boolean iteration and non-null native rotations observed by name. */
internal class Forge1165GameRuleBooleanPass(private val marker:Path):Pass {
    override val name="Forge typed game rule boolean"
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
    private fun qn(t:javax.lang.model.type.TypeMirror?):String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()






    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val d=DiagnosticCollector<JavaFileObject>()
        c.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=c.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val rules=task.elements.getTypeElement(owner)
            require(rules?.kind==ElementKind.CLASS && tr.getPath(rules)==null)
            val values=task.elements.getTypeElement("$owner.BooleanValue")
            require(values?.kind==ElementKind.CLASS && values.enclosingElement==rules && tr.getPath(values)==null)
            val key=listOf("RuleKey","Key").mapNotNull { task.elements.getTypeElement("$owner.$it") }
                .singleOrNull() ?:error("Pinned GameRules boolean key type not found")
            require(key.kind==ElementKind.CLASS && key.enclosingElement==rules && tr.getPath(key)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val seen=linkedMapOf<VariableElement,MethodTree>()
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val refs=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun inMethod(p:TreePath):MethodTree? {
                    var q=p.parentPath
                    while(q!=null) {
                        when(val c=q.leaf) {
                            is MethodTree ->return c
                            is ClassTree,is LambdaExpressionTree ->return null
                        }
                        q=q.parentPath
                    }
                    return null
                }
                fun nominal(p:TreePath):Pair<Tree,Edit>? {
                    val r=span(p.leaf) ?:return null
                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')) || tr.getElement(p)!=rules)return null
                    return p.leaf to Edit(r.first,r.last+1,targetType)
                }
                fun fresh(p:TreePath):Pair<Tree,Edit>? {
                    val t=p.leaf as? NewClassTree ?:return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    if(m.kind!=ElementKind.CONSTRUCTOR || m.enclosingElement!=rules || Modifier.PUBLIC !in m.modifiers ||
                        m.parameters.isNotEmpty() || t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty() ||
                        t.classBody!=null || t.enclosingExpression!=null)return null
                    return nominal(TreePath(p,t.identifier))
                }
                fun move(p:List<Pair<Tree,Edit>>,tail:List<Edit> =emptyList()):List<Edit> {
                    types.addAll(p.map { it.first })
                    return if(old)p.map { it.second }+tail else emptyList()
                }
                fun ruleKey(p:TreePath):Triple<String,Pair<Tree,Edit>,Edit>? {
                    val t=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    val r=span(t) ?:return null
                    val n=t.identifier.toString()
                    val i=r.last+1-n.length
                    val ty=e.asType() as? DeclaredType ?:return null
                    val new=when(n) {
                        "DO_MOB_SPAWNING","RULE_DOMOBSPAWNING"->"RULE_DOMOBSPAWNING"
                        "DO_DAYLIGHT_CYCLE","RULE_DAYLIGHT"->"RULE_DAYLIGHT"
                        else->null
                    }?:return null
                    if(e.kind!=ElementKind.FIELD || e.enclosingElement!=rules || tr.getPath(e)!=null ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        ty.asElement()!=key || qn(ty.typeArguments.singleOrNull())!=values.qualifiedName.toString() ||
                        i<r.first || f.text.substring(i,r.last+1)!=n)return null
                    return Triple(new,nominal(TreePath(p,t.expression))?:return null,Edit(i,r.last+1,new))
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
                        if(e!=null && qn(e.asType())==owner) {
                            val a=t.initializer?.let { fresh(TreePath(p,it)) }
                            val b=nominal(TreePath(p,t.type))
                            val method=inMethod(p)
                            if(a!=null && b!=null && method!=null && e.kind==ElementKind.LOCAL_VARIABLE &&
                                Modifier.FINAL in e.modifiers) {
                                seen[e]=method
                                hits.add(Hit(mark(t),"local",move(listOf(a,b))))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && v==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(v)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList())); blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel);val rp=TreePath(sp,sel.expression)
                            val m=tr.getElement(sp) as? ExecutableElement
                            val e=tr.getElement(rp)
                            if(m?.enclosingElement==rules || qn(tr.getTypeMirror(rp))==owner) {
                                val a=t.arguments.singleOrNull()?.let { ruleKey(TreePath(p,it)) }
                                val ctor=fresh(rp)
                                val local=e is VariableElement && e in seen && seen[e]===inMethod(p) &&
                                    sel.expression.kind==Tree.Kind.IDENTIFIER
                                val par=m?.parameters?.singleOrNull()?.asType() as? DeclaredType
                                if(m!=null && m.enclosingElement==rules && Modifier.PUBLIC in m.modifiers &&
                                    Modifier.STATIC !in m.modifiers && m.simpleName.contentEquals("getBoolean") &&
                                    m.returnType.kind==TypeKind.BOOLEAN && par?.asElement()==key &&
                                    qn(par.typeArguments.singleOrNull())==values.qualifiedName.toString() &&
                                    a!=null && t.typeArguments.isEmpty() && (local || ctor!=null)) {
                                    refs.add(sel.expression)
                                    hits.add(Hit(mark(t),a.first+":"+local,move(listOfNotNull(ctor,a.second),listOf(a.third))))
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
                    if((e==rules && p.leaf !in types) || (e in seen && p.leaf !in refs)) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && d.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(hint!=null) { blocked=true;hits.add(Hit(mark(hint),null,emptyList())) }
                }
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production game-rule-boolean source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production game-rule-boolean source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Legacy-format cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected game-rule-boolean profile and two independently pinned stock SDKs" }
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
                return held("Game rule boolean requires freshly constructed exact native GameRules and its proved nonescaping stock key observation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping game-rule-boolean source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted game rule did not rebind to the same proved native boolean key")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Legacy formatting proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact local stock game rule boolean observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed game-rule-boolean proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-game-rule-boolean-v1"
        private const val oldType="net.minecraft.world.GameRules"
        private const val targetType="net.minecraft.world.level.GameRules"
    }
}
