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

/** Move stock ordered vector turn iteration and non-null native rotations observed by name. */
internal class Forge1165VectorTurnPass(private val marker:Path, private val componentProduct:Boolean=false):Pass {
    private val selector=if(componentProduct)productProfile else profile
    override val name=if(componentProduct)"Forge typed owned finite vector component product" else "Forge typed vector turn"
    override val order=99
    override val registeredRuleIds=setOf(selector)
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
            val vec=task.elements.getTypeElement(owner)
            require(vec?.kind==ElementKind.CLASS && tr.getPath(vec)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(selector,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun numeric(p:TreePath,bound:Double):Boolean {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    val unary=q.leaf as? UnaryTree
                    if(unary!=null && unary.kind in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS))
                        q=TreePath(q,unary.expression)
                    val n=(q.leaf as? LiteralTree)?.value as? Number
                    if(n!=null)return n.toDouble().isFinite() && kotlin.math.abs(n.toDouble())<=bound
                    return tr.getTypeMirror(p)?.kind in setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.INT,TypeKind.LONG,TypeKind.CHAR)
                }
                fun constructor(p:TreePath): Edit? {
                    val t=p.leaf as? NewClassTree ?:return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    val id=t.identifier
                    val r=span(id) ?:return null
                    val typed=tr.getElement(TreePath(p,id))
                    if(m.enclosingElement!=vec || typed!=vec || !m.modifiers.contains(Modifier.PUBLIC) ||
                        m.parameters.map { it.asType().kind }!=List(3){TypeKind.DOUBLE} ||
                        t.arguments.size!=3 || t.arguments.any { !numeric(TreePath(p,it),1.0e100) } ||
                        t.classBody!=null || t.enclosingExpression!=null || t.typeArguments.isNotEmpty() ||
                        f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,targetType)
                }
                fun coordinate(p:TreePath):String? {
                    val q=p.parentPath ?:return null
                    val node=q.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(q) as? VariableElement ?:return null
                    return e.simpleName.toString().takeIf {
                        node.expression===p.leaf && e.enclosingElement==vec && tr.getPath(e)==null &&
                        e.kind==ElementKind.FIELD && e.asType().kind==TypeKind.DOUBLE &&
                        e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) && Modifier.STATIC !in e.modifiers &&
                        it in setOf("x","y","z")
                    }
                }
                fun tail(p:TreePath):Pair<List<Pair<Tree,Edit>>,String>? {
                    var q=p
                    val es=mutableListOf<Pair<Tree,Edit>>()
                    var route=""
                    for(step in 0..2) {
                        val qp=q.parentPath ?:return null
                        val s=qp.leaf as? MemberSelectTree ?:return null
                        if(s.expression!==q.leaf)return null
                        val e=tr.getElement(qp)
                        if(e is VariableElement && e.enclosingElement==vec && e.kind==ElementKind.FIELD &&
                            e.simpleName.toString() in listOf("x","y","z") && e.asType().kind==TypeKind.DOUBLE &&
                            e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) && Modifier.STATIC !in e.modifiers) 
                            return es to (route+e.simpleName)
                        if(step==2 || e !is ExecutableElement || e.enclosingElement!=vec || qn(e.returnType)!=owner ||
                            Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers)return null
                        val ap=qp.parentPath ?:return null
                        val a=ap.leaf as? MethodInvocationTree ?:return null
                        if(a.methodSelect!==s || a.typeArguments.isNotEmpty() || a.arguments.size!=e.parameters.size)return null
                        when(e.simpleName.toString()) {
                            "scale" -> {
                                if(route.isNotEmpty() || e.parameters.map { it.asType().kind }!=listOf(TypeKind.DOUBLE) ||
                                    !numeric(TreePath(ap,a.arguments.single()),1.0e100))return null
                                route+="scale:"
                            }
                            "add" -> {
                                if("add:" in route)return null
                                val types=e.parameters.map { it.asType().kind }
                                if(types==List(3){TypeKind.DOUBLE}) {
                                    if(a.arguments.any { !numeric(TreePath(ap,it),1.0e100) })return null
                                    route+="add:"
                                } else {
                                    if(e.parameters.size!=1 || qn(e.parameters[0].asType())!=owner)return null
                                    val rhs=TreePath(ap,a.arguments.single())
                                    val r=constructor(rhs) ?:return null
                                    es.add((rhs.leaf as NewClassTree).identifier to r)
                                    route+="vec-add:"
                                }
                            }
                            else -> return null
                        }
                        q=ap
                    }
                    return null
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
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && v==owner && old) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList())); blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        val n=sel?.identifier?.toString()
                        val kind=if(componentProduct) {
                            when(n) { "mul"->if(old)"multiply" else null; "multiply"->"multiply";else->null }
                        } else when(n) { "rotateYaw","yRot"->"yRot"; "rotatePitch","xRot"->"xRot";else->null }
                        if(sel!=null && n!=null && kind!=null) {
                            val sp=TreePath(p,sel)
                            val rp=TreePath(sp,sel.expression)
                            val m=tr.getElement(sp) as? ExecutableElement
                            if(m?.enclosingElement==vec || qn(tr.getTypeMirror(rp))==owner) {
                                val primary=constructor(rp)
                                val out=if(componentProduct)coordinate(p)?.let { emptyList<Pair<Tree,Edit>>() to it } else tail(p)
                                val argsTyped=if(componentProduct) {
                                    m?.parameters?.map { it.asType().kind }==List(3){TypeKind.DOUBLE} &&
                                        t.arguments.size==3 && t.arguments.all { numeric(TreePath(p,it),1.0e100) }
                                } else {
                                    m?.parameters?.map { it.asType().kind }==listOf(TypeKind.FLOAT) &&
                                        t.arguments.size==1 && numeric(TreePath(p,t.arguments.single()),Float.MAX_VALUE.toDouble())
                                }
                                val rs=span(sel)
                                val i=rs?.let { it.last+1-n.length }
                                if(m!=null && m.enclosingElement==vec && qn(m.returnType)==owner &&
                                    Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
                                    argsTyped && t.typeArguments.isEmpty() &&
                                    primary!=null && out!=null && rs!=null && i!=null && i>=rs.first && f.text.substring(i,rs.last+1)==n) {
                                    types.add((rp.leaf as NewClassTree).identifier)
                                    out.first.forEach { (r,_) -> types.add(r) }
                                    val edits=if(old)listOf(primary)+out.first.map { it.second }+
                                        (if(kind!=n)listOf(Edit(i,rs.last+1,kind))else emptyList()) else emptyList()
                                    hits.add(Hit(mark(t),kind+":"+out.second,edits))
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
                for(p in scanned)if(tr.getElement(p)==vec && p.leaf !in types) {
                    blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                }
                if(old && hits.isEmpty() && d.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val explicit=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner }
                    val qualified=scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production vector-turn source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production vector-turn source: $f"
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
            require(parts.size==3 && parts[0]==selector) { "Expected vector-turn profile and two independently pinned stock SDKs" }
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
                return held(if(componentProduct) "Component product requires a fresh finite vector, three statically finite primitive factors, and an immediate native coordinate read; NaN payloads and escaping vectors are not migrated" else "Vector rotation requires a freshly constructed bounded vector and bounded float angle, with a nonescaping native primitive coordinate observation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping vector-turn source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted vector did not rebind to the same selected native operation and primitive result")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Vector proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(componentProduct) "Preserve native component multiplication, argument order, and observed coordinate" else "Rebind stock vector preserving the native float angle and observed coordinate",it.before,it.after,Confidence.HIGH,selector)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed vector-turn proof failed"))
        }
    }

    companion object {
        const val productProfile="forge-native-java-owned-finite-vector-component-product-v1"
        const val profile="forge-native-java-vector-turn-v1"
        private const val oldType="net.minecraft.util.math.vector.Vector3d"
        private const val targetType="net.minecraft.world.phys.Vec3"
    }
}
