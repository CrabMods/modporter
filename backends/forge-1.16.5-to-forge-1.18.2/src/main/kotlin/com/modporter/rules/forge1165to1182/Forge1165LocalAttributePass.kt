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

/** Move stock ordered local attribute iteration and non-null native rotations observed by name. */
internal class Forge1165LocalAttributePass(private val marker:Path):Pass {
    override val name="Forge typed local attribute"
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
            val pkg=if(old)oldPackage else targetPackage
            val own=linkedMapOf(
                (if(old)"ModifiableAttributeInstance" else "AttributeInstance") to "AttributeInstance",
                "RangedAttribute" to "RangedAttribute",
                "AttributeModifier" to "AttributeModifier"
            )
            val ns=own.keys.associateWith { source ->
                requireNotNull(task.elements.getTypeElement("$pkg.$source")).also {
                    require(it.kind==ElementKind.CLASS && tr.getPath(it)==null)
                }
            }
            val instance=ns.getValue(if(old)"ModifiableAttributeInstance" else "AttributeInstance")
            val ranged=ns.getValue("RangedAttribute")
            val modifier=ns.getValue("AttributeModifier")
            val op=requireNotNull(task.elements.getTypeElement("$pkg.AttributeModifier.Operation"))
            require(op.kind==ElementKind.ENUM && op.enclosingElement==modifier && tr.getPath(op)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val seenLocals=linkedMapOf<VariableElement,MethodTree>()
                val operations=linkedMapOf<VariableElement,MutableSet<String>>()
                fun directMethod(path:TreePath):MethodTree? {
                    var q=path.parentPath
                    while(q!=null) {
                        when(val t=q.leaf) {
                            is MethodTree -> return t
                            is LambdaExpressionTree, is ClassTree -> return null
                        }
                        q=q.parentPath
                    }
                    return null
                }
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val references=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val callbacks=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun qualification(p:TreePath,e:TypeElement):Pair<Tree,Edit>? {
                    val t=p.leaf;val r=span(t)?:return null
                    if(tr.getElement(p)!=e || f.text.substring(r) !in setOf(e.qualifiedName.toString(),e.simpleName.toString()))return null
                    return t to Edit(r.first,r.last+1,targetPackage+"."+own.getValue(e.simpleName.toString()))
                }
                fun numeric(t:Tree):Double? {
                    var operand = t
                    while (true) {
                        val parens = operand as? ParenthesizedTree ?: break
                        operand = parens.expression
                    }
                    var sign=1.0
                    val unary = operand as? UnaryTree
                    if (unary != null && unary.kind in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS)) {
                        if (unary.kind==Tree.Kind.UNARY_MINUS) sign=-1.0
                        operand = unary.expression
                    }
                    val n=(operand as? LiteralTree)?.value as? Number ?:return null
                    return (sign*n.toDouble()).takeIf { it.isFinite() && kotlin.math.abs(it)<=1.0e100 }
                }
                fun string(t:Tree):String?=(t as? LiteralTree)?.value as? String
                fun fresh(p:TreePath,e:TypeElement, params:List<String>):NewClassTree? {
                    val t=p.leaf as? NewClassTree ?:return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    if(m.enclosingElement!=e || Modifier.PUBLIC !in m.modifiers || m.parameters.map { it.asType().toString().substringBefore('<') }!=params ||
                        t.arguments.size!=params.size || t.typeArguments.isNotEmpty() || t.enclosingExpression!=null ||
                        t.classBody!=null || tr.getElement(TreePath(p,t.identifier))!=e)return null
                    return t
                }
                fun alloc(p:TreePath):List<Pair<Tree,Edit>>? {
                    val t=fresh(p,instance,listOf("$pkg.Attribute","java.util.function.Consumer"))?:return null
                    val a=TreePath(p,t.arguments[0]);val l=t.arguments[1] as? LambdaExpressionTree ?:return null
                    if(l.parameters.size!=1 || (l.body as? BlockTree)?.statements?.isEmpty()!=true)return null
                    val lr=span(l)?:return null
                    val atom=Regex.escape(l.parameters.single().name.toString())
                    val expected=Regex("(?:$atom|\\(\\s*$atom\\s*\\))\\s*->\\s*\\{\\s*}")
                    if(!f.text.substring(lr).matches(expected))return null
                    val attr=fresh(a,ranged,listOf("java.lang.String","double","double","double"))?:return null
                    val v=attr.arguments.drop(1).map { numeric(it) ?:return null }
                    if(string(attr.arguments[0]).isNullOrBlank() || v[1]>v[0] || v[0]>v[2])return null
                    return listOf(
                        qualification(TreePath(p,t.identifier),instance)?:return null,
                        qualification(TreePath(a,attr.identifier),ranged)?:return null
                    )
                }
                fun mod(p:TreePath):Pair<String,List<Pair<Tree,Edit>>>? {
                    val t=fresh(p,modifier,listOf("java.util.UUID","java.lang.String","double","$pkg.AttributeModifier.Operation"))?:return null
                    if(string(t.arguments[1])==null || numeric(t.arguments[2])==null)return null
                    val up=TreePath(p,t.arguments[0])
                    val sel=(up.leaf as? MethodInvocationTree)?.methodSelect as? MemberSelectTree ?:return null
                    val id=tr.getElement(TreePath(up,sel)) as? ExecutableElement ?:return null
                    val rawUuid=(up.leaf as MethodInvocationTree).arguments.singleOrNull()?.let { string(it) }?:return null
                    if((id.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.util.UUID")!=true ||
                        !id.simpleName.contentEquals("fromString") || Modifier.STATIC !in id.modifiers ||
                        !rawUuid.matches(Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")) ||
                        tr.getElement(TreePath(TreePath(up,sel),sel.expression))!=id.enclosingElement)return null
                    val const=t.arguments[3] as? MemberSelectTree ?:return null
                    val family=const.expression as? MemberSelectTree ?:return null
                    val cp=TreePath(p,const);val fp=TreePath(cp,family)
                    val candidate=tr.getElement(cp) as? VariableElement ?:return null
                    if(candidate.kind!=ElementKind.ENUM_CONSTANT || candidate.enclosingElement!=op || tr.getPath(candidate)!=null ||
                        tr.getElement(fp)!=op || candidate.simpleName.toString() !in setOf("ADDITION","MULTIPLY_BASE","MULTIPLY_TOTAL"))return null
                    return candidate.simpleName.toString() to listOf(
                        qualification(TreePath(p,t.identifier),modifier)?:return null,
                        qualification(TreePath(fp,family.expression),modifier)?:return null
                    )
                }
                fun edits(p:List<Pair<Tree,Edit>>,others:List<Edit> = emptyList()):List<Edit> {
                    types.addAll(p.map { it.first })
                    return if(old)p.map { it.second } + others else emptyList()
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
                        if(e!=null && qn(e.asType())==instance.qualifiedName.toString()) {
                            val a=t.initializer?.let { alloc(TreePath(p,it)) }
                            val b=qualification(TreePath(p,t.type),instance)
                            val method=directMethod(p)
                            if(a!=null && b!=null && method!=null && e.kind==ElementKind.LOCAL_VARIABLE && Modifier.FINAL in e.modifiers) {
                                seenLocals[e]=method
                                callbacks.add((t.initializer as NewClassTree).arguments[1])
                                hits.add(Hit(mark(t),"instance",edits(listOf(b)+a)))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitLambdaExpression(t:LambdaExpressionTree,x:Unit) {
                        if(t !in callbacks)super.visitLambdaExpression(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && ns.values.any { it.qualifiedName.contentEquals(v) }) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(v)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && v.startsWith(pkg+".")) { hits.add(Hit(mark(t),null,emptyList()));blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel);val rp=TreePath(sp,sel.expression)
                            val m=tr.getElement(sp) as? ExecutableElement
                            val e=tr.getElement(rp)
                            val n=sel.identifier.toString()
                            if(m?.enclosingElement==instance || qn(tr.getTypeMirror(rp))==instance.qualifiedName.toString()) {
                                val prim=t.arguments.singleOrNull()?.let { numeric(it) }
                                val target=when(n) {
                                    "applyPersistentModifier","addPermanentModifier"->"addPermanentModifier"
                                    "applyNonPersistentModifier","addTransientModifier"->"addTransientModifier"
                                    else->n
                                }
                                val args=m?.parameters?.map { it.asType().toString() }
                                val modifierUse=target in setOf("addPermanentModifier","addTransientModifier") &&
                                    args==listOf(modifier.qualifiedName.toString())
                                val fresh=if(modifierUse)t.arguments.singleOrNull()?.let { mod(TreePath(p,it)) }else null
                                val nativeClosed=m!=null && m.enclosingElement==instance && Modifier.PUBLIC in m.modifiers &&
                                    Modifier.STATIC !in m.modifiers && t.typeArguments.isEmpty() && when(target) {
                                        "addPermanentModifier","addTransientModifier"-> modifierUse && fresh!=null && m.returnType.kind==TypeKind.VOID
                                        "setBaseValue"->args==listOf("double") && prim!=null && m.returnType.kind==TypeKind.VOID
                                        "getValue","getBaseValue"->args==emptyList<String>() && t.arguments.isEmpty() && m.returnType.kind==TypeKind.DOUBLE
                                        else->false
                                    }
                                val r=span(sel);val i=r?.let { it.last+1-n.length }
                                if(nativeClosed && e is VariableElement && e in seenLocals &&
                                    seenLocals[e]===directMethod(p) && sel.expression.kind==Tree.Kind.IDENTIFIER &&
                                    r!=null && i!=null && i>=r.first && f.text.substring(i,r.last+1)==n &&
                                    (fresh==null || operations.getOrPut(e) { linkedSetOf() }.add(fresh.first))) {
                                    references.add(sel.expression)
                                    hits.add(Hit(mark(t),target+(fresh?.let { ":"+it.first } ?: ""),
                                        edits(fresh?.second.orEmpty(),if(old && target!=n)listOf(Edit(i,r.last+1,target))else emptyList())))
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
                    if((e in ns.values && p.leaf !in types) || (e in seenLocals && p.leaf !in references)) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && d.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val explicit=u.imports.firstOrNull { !it.isStatic && ns.values.any { e -> e.qualifiedName.contentEquals(it.qualifiedIdentifier.toString()) } }
                    val qualified=scanned.firstOrNull { ns.values.any { e -> e.qualifiedName.contentEquals(it.leaf.toString()) } }?.leaf
                    val hint=explicit ?: qualified
                    if(hint!=null) {
                        blocked=true;hits.add(Hit(mark(hint),null,emptyList()))
                    }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production local-attribute source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production local-attribute source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected local-attribute profile and two independently pinned stock SDKs" }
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
                return held("Attribute requires a fresh ranged local, one modifier site per native operation, and no object or callback escape")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping local-attribute source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted attribute did not rebind to the same native operation and observations")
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
                Change(it.path,1,"Rebind local stock attribute with the same modifier operation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed local-attribute proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-local-attribute-v1"
        private const val oldPackage="net.minecraft.entity.ai.attributes"
        private const val targetPackage="net.minecraft.world.entity.ai.attributes"
    }
}
