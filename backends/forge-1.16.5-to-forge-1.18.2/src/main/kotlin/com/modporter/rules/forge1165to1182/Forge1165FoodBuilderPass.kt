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

/** Rebind a fresh effect-free native food builder and its closed primitive observations. */
internal class Forge1165FoodBuilderPass(private val marker:Path):Pass {
    override val name="Forge typed food builder"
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
            val food=task.elements.getTypeElement(owner)
            val builder=task.elements.getTypeElement("$owner.Builder")
            require(food?.kind==ElementKind.CLASS && builder?.kind==ElementKind.CLASS && builder.enclosingElement==food &&
                tr.getPath(food)==null && tr.getPath(builder)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val seen=linkedMapOf<VariableElement,MethodTree>()
                fun methodScope(p:TreePath):MethodTree? {
                    var q=p.parentPath
                    while(q!=null) {
                        when(val v=q.leaf) {
                            is MethodTree ->return v
                            is ClassTree,is LambdaExpressionTree ->return null
                        }
                        q=q.parentPath
                    }
                    return null
                }
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val refs=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun parenthesized(p:TreePath):TreePath {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    return q
                }
                fun qualified(p:TreePath):Pair<Tree,Edit>? {
                    val r=span(p.leaf) ?:return null
                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')) || tr.getElement(p)!=food)return null
                    return p.leaf to Edit(r.first,r.last+1,targetType)
                }
                fun callEdit(s:MemberSelectTree,name:String):Edit? {
                    val r=span(s) ?:return null
                    val i=r.last+1-s.identifier.length
                    if(i<r.first || f.text.substring(i,r.last+1)!=s.identifier.toString())return null
                    return Edit(i,r.last+1,name)
                }
                fun chain(p:TreePath):Triple<Tree,Edit,List<Edit>>? {
                    var q=parenthesized(p)
                    val ops=mutableListOf<Edit>()
                    for (i in 0..32) {
                        when(val node=q.leaf) {
                            is NewClassTree -> {
                                val m=tr.getElement(q) as? ExecutableElement ?:return null
                                val id=node.identifier as? MemberSelectTree ?:return null
                                val sp=TreePath(q,id)
                                if(i==0 || m.kind!=ElementKind.CONSTRUCTOR || m.enclosingElement!=builder ||
                                    Modifier.PUBLIC !in m.modifiers || m.parameters.isNotEmpty() || node.arguments.isNotEmpty() ||
                                    node.classBody!=null || node.enclosingExpression!=null || node.typeArguments.isNotEmpty() ||
                                    !id.identifier.contentEquals("Builder") || tr.getElement(sp)!=builder)return null
                                val (src,change)=qualified(TreePath(sp,id.expression))?:return null
                                return Triple(src,change,ops)
                            }
                            is MethodInvocationTree -> {
                                val s=node.methodSelect as? MemberSelectTree ?:return null
                                val sp=TreePath(q,s);val m=tr.getElement(sp) as? ExecutableElement ?:return null
                                val n=s.identifier.toString()
                                if(m.enclosingElement!=builder || Modifier.PUBLIC !in m.modifiers || Modifier.STATIC in m.modifiers ||
                                    node.typeArguments.isNotEmpty() || node.arguments.size!=m.parameters.size)return null
                                val call=when(n) {
                                    "build" -> "build" to emptyList()
                                    "hunger","nutrition" -> "nutrition" to listOf(TypeKind.INT)
                                    "saturation","saturationMod" -> "saturationMod" to listOf(TypeKind.FLOAT)
                                    "meat" -> "meat" to emptyList()
                                    "setAlwaysEdible","alwaysEat" -> "alwaysEat" to emptyList()
                                    "fastToEat","fast" -> "fast" to emptyList()
                                    else -> return null
                                }
                                if((i==0)!=(n=="build") || qn(m.returnType)!=(if(i==0) owner else "$owner.Builder") ||
                                    m.parameters.map { it.asType().kind }!=call.second)return null
                                if(old && n!=call.first)ops.add(callEdit(s,call.first)?:return null)
                                q=parenthesized(TreePath(sp,s.expression))
                            }
                            else -> return null
                        }
                    }
                    return null
                }
                fun edits(c:Triple<Tree,Edit,List<Edit>>,other:List<Pair<Tree,Edit>> = emptyList(),end:List<Edit> = emptyList()):List<Edit> {
                    types.add(c.first);types.addAll(other.map { it.first })
                    return if(old)listOf(c.second)+c.third+other.map{it.second}+end else emptyList()
                }
                fun observer(m:ExecutableElement):String? {
                    if(m.enclosingElement!=food || m.parameters.isNotEmpty() ||
                        Modifier.PUBLIC !in m.modifiers || Modifier.STATIC in m.modifiers)return null
                    val k=m.returnType.kind
                    return when(m.simpleName.toString()) {
                        "getHealing","getNutrition"->"getNutrition".takeIf { k==TypeKind.INT }
                        "getSaturation","getSaturationModifier"->"getSaturationModifier".takeIf { k==TypeKind.FLOAT }
                        "canEatWhenFull","canAlwaysEat"->"canAlwaysEat".takeIf { k==TypeKind.BOOLEAN }
                        "isFastEating","isFastFood"->"isFastFood".takeIf { k==TypeKind.BOOLEAN }
                        "isMeat"->"isMeat".takeIf { k==TypeKind.BOOLEAN }
                        else->null
                    }
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        val p=currentPath;val e=tr.getElement(p) as? VariableElement
                        if(e!=null && qn(e.asType())==owner) {
                            val a=t.initializer?.let { chain(TreePath(p,it)) }
                            val q=qualified(TreePath(p,t.type))
                            val method=methodScope(p)
                            val finalLocal=e.kind==ElementKind.LOCAL_VARIABLE && Modifier.FINAL in e.modifiers
                            if(a!=null && q!=null && method!=null && finalLocal) {
                                seen[e]=method;hits.add(Hit(mark(t),"closed-value",edits(a,listOf(q))))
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
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList()));blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath;val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel);val rp=parenthesized(TreePath(sp,sel.expression))
                            val m=tr.getElement(sp) as? ExecutableElement
                            if(m?.enclosingElement==food || qn(tr.getTypeMirror(rp))==owner) {
                                val n=m?.let { observer(it) }
                                val e=tr.getElement(rp)
                                val a=chain(rp)
                                val local=e is VariableElement && e in seen && seen[e]===methodScope(p) && rp.leaf.kind==Tree.Kind.IDENTIFIER
                                if(n!=null && t.arguments.isEmpty() && t.typeArguments.isEmpty() && (a!=null || local)) {
                                    val tail=if(old && n!=sel.identifier.toString()) {
                                        listOfNotNull(callEdit(sel,n))
                                    }else emptyList()
                                    if(old && n!=sel.identifier.toString() && tail.isEmpty())hits.add(Hit(mark(t),null,emptyList()))
                                    else {
                                        refs.add(rp.leaf)
                                        hits.add(Hit(mark(t),n+":"+local,if(a!=null)edits(a,end=tail) else tail))
                                    }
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
                    if((e==food && p.leaf !in types) || (e in seen && p.leaf !in refs)) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production food-builder source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production food-builder source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected food-builder profile and two independently pinned stock SDKs" }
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
                return held("Food builder requires the exact fresh effect-free native chain and a nonescaping primitive observation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping food-builder source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted food did not rebind to the same native scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Food builder proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact local stock food builder observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed food-builder proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-food-builder-v1"
        private const val oldType="net.minecraft.item.Food"
        private const val targetType="net.minecraft.world.food.FoodProperties"
    }
}
