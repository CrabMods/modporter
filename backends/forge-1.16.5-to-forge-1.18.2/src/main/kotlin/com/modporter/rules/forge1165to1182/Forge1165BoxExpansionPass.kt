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

/** Preserves immutable native expansion versus inflation for locally closed boxes. */
internal class Forge1165BoxExpansionPass(private val marker:Path):Pass {
    override val name="Forge typed closed scalar box expansion"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val from:Int,val to:Int,val replacement:String)
    private data class Origin(val variable:VariableElement,val method:MethodTree,val edits:MutableList<Edit>) {
        val uses=mutableListOf<String>()
        var escaped=false
    }
    private data class Hit(val mark:RuleExecution.Match,val origin:Origin?)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private fun qn(m:javax.lang.model.type.TypeMirror?):String? =
        ((m as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()
    private fun ascent(p:TreePath)=generateSequence(p) { it.parentPath }.map { it.leaf }

    private fun check(source:List<Snapshot>,sdk:Path,old:Boolean,trace:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Box source binding needs a full JDK" }
        val d=DiagnosticCollector<JavaFileObject>()
        c.getStandardFileManager(d,null,Charsets.UTF_8).use { manager ->
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val byUri=source.associateBy { it.file.toUri() }
            val task=c.getTask(null,manager,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,source.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val trees=Trees.instance(task)
            val owner=if(old) oldType else targetType
            val spellings=setOf(owner,owner.substringAfterLast('.'))
            val calls=if(old) sourceOperations else targetOperations
            val all=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=byUri.getValue(u.sourceFile.toUri())
                val pos=trees.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                val knownTypes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val handledCalls=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun change(t:Tree,names:Set<String>,replacement:String):Edit?=span(t)?.let {
                    if(f.text.substring(it) in names) Edit(it.first,it.last+1,replacement) else null
                }
                fun match(t:Tree)=trace.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun binary(e:javax.lang.model.element.Element?):Boolean {
                    if(e==null || trees.getPath(e)!=null || Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers)return false
                    val t=e.enclosingElement as? TypeElement ?:return false
                    return t.qualifiedName.contentEquals(owner) && trees.getPath(t)==null
                }
                fun observer(p:TreePath):String? {
                    val x=trees.getElement(p) as? VariableElement ?:return null
                    return x.simpleName.toString().takeIf { it in fields && binary(x) && x.kind==ElementKind.FIELD &&
                        x.asType().kind==TypeKind.DOUBLE && Modifier.FINAL in x.modifiers }
                }
                fun numeric(p:TreePath,args:List<ExpressionTree>)=args.all { trees.getTypeMirror(TreePath(p,it))?.kind in scalars }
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
                        val imported=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && imported.substringAfterLast('.')=="net")blocked=true
                        if(old && !t.isStatic && imported==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitNewClass(t:NewClassTree,x:Unit) {
                        val p=currentPath;val k=trees.getElement(p) as? ExecutableElement
                        val type=(k?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        val token=t.identifier.toString()
                        if(type==owner || token==owner || (k==null && token in spellings && imports.isNotEmpty())) {
                            val m=match(t)
                            fun bind():Origin? {
                                if(k==null || !binary(k) || k.kind!=ElementKind.CONSTRUCTOR || t.classBody!=null ||
                                    t.typeArguments.isNotEmpty() || t.enclosingExpression!=null || t.arguments.size!=6 ||
                                    k.parameters.map { it.asType().kind }!=List(6) { TypeKind.DOUBLE } || !numeric(p,t.arguments))return null
                                val parent=p.parentPath ?:return null
                                val decl=parent.leaf as? VariableTree ?:return null
                                val v=trees.getElement(parent) as? VariableElement ?:return null
                                val method=ascent(parent).filterIsInstance<MethodTree>().firstOrNull() ?:return null
                                if(v.kind!=ElementKind.LOCAL_VARIABLE || qn(v.asType())!=owner || decl.initializer!==t)return null
                                val edits=if(!old) emptyList() else listOf(
                                    change(decl.type,spellings,targetType) ?:return null,
                                    change(t.identifier,spellings,targetType) ?:return null,
                                )
                                knownTypes.add(decl.type);knownTypes.add(t.identifier)
                                return Origin(v,method,edits.toMutableList())
                            }
                            hits.add(Hit(m,bind()))
                        }
                        super.visitNewClass(t,x)
                    }
                }.scan(u,Unit)
                val origins=hits.mapNotNull { h->h.origin?.let { it.variable to it } }.toMap()
                object:TreePathScanner<Unit,Unit>() {
                    fun checkType(p:TreePath) {
                        val t=trees.getElement(p) as? TypeElement ?:return
                        if(old && t.qualifiedName.contentEquals(owner) && p.leaf !in knownTypes)blocked=true
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {}
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        checkType(currentPath)
                        super.visitMemberSelect(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        val p=currentPath
                        checkType(p)
                        val o=origins[trees.getElement(p)]
                        if(o!=null) {
                            fun consume():Boolean {
                                if(ascent(p).takeWhile { it!==o.method }.any { it is LambdaExpressionTree || it is ClassTree || it is MethodTree })return false
                                val selectPath=p.parentPath ?:return false
                                val select=selectPath.leaf as? MemberSelectTree ?:return false
                                if(select.expression!==t)return false
                                observer(selectPath)?.let { o.uses.add("read:"+it);return true }
                                val mt=selectPath.parentPath ?:return false
                                val call=mt.leaf as? MethodInvocationTree ?:return false
                                val raw=select.identifier.toString()
                                val dest=calls[raw] ?:return false
                                val m=trees.getElement(mt) as? ExecutableElement ?:return false
                                val n=call.arguments.size
                                if(call.methodSelect!==select || call.typeArguments.isNotEmpty() ||
                                    (if(dest=="expandTowards") n!=3 else n !in setOf(1,3)) ||
                                    !binary(m) || qn(m.returnType)!=owner || m.parameters.size!=n ||
                                    m.parameters.any { it.asType().kind!=TypeKind.DOUBLE } || !numeric(mt,call.arguments))return false
                                var app=mt
                                while(app.parentPath?.leaf is ParenthesizedTree)app=app.parentPath
                                val use=app.parentPath ?:return false
                                val role=when(val node=use.leaf) {
                                    is ExpressionStatementTree -> if(node.expression===app.leaf)"discard" else return false
                                    is MemberSelectTree -> if(node.expression===app.leaf)observer(use) ?:return false else return false
                                    else -> return false
                                }
                                if(old && raw!=dest) {
                                    val r=span(select) ?:return false
                                    if(!f.text.substring(r).endsWith("."+raw))return false
                                    o.edits.add(Edit(r.last+1-raw.length,r.last+1,dest))
                                }
                                handledCalls.add(call)
                                o.uses.add("transform:"+dest+":"+n+":"+role)
                                return true
                            }
                            if(!consume())o.escaped=true
                        }
                        super.visitIdentifier(t,x)
                    }
                }.scan(u,Unit)
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val m=trees.getElement(currentPath) as? ExecutableElement
                        if(m!=null && binary(m) && m.simpleName.toString() in calls && t !in handledCalls)
                            hits.add(Hit(match(t),null))
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                all[f.file]=Result(hits,imports,blocked)
            }
            return all to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production AABB source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production AABB source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "AABB cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult {
        return try {
            val raw=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val values=raw.removeSuffix("\n").split('\n')
            require(values.size==3 && values[0]==profile) { "Expected native scalar AABB profile plus two pinned SDKs" }
            val a=Path.of(values[1]);val b=Path.of(values[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(a,b)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if(before.isEmpty())return PassResult(name,emptyList())
            val trace=RuleExecution()
            val (old,valid)=check(before,a,true,trace)
            val hits=old.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.mark.refuse(reason) }
                return trace.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty())return PassResult(name,emptyList())
            if(!valid || old.values.any { it.blocked } || hits.any { it.origin?.let { c->c.escaped || c.uses.isEmpty() }!=false })
                return held("Scalar box expansion requires an exact fresh six-scalar box, closed observations, and only proven discarded or primitive-projected results")
            if(hits.none { h->h.origin?.uses?.any { it.startsWith("transform:") }==true })
                return held("No closed scalar transform of an exact local box was proved")
            val output=before.map { f->
                val group=old.getValue(f.file)
                val boxes=group.hits.map { requireNotNull(it.origin) }
                val imports=if(boxes.isEmpty())emptyList() else group.imports
                val edits=(imports+boxes.flatMap { it.edits }).distinct().sortedByDescending { it.from }
                require(edits.zipWithNext().all { (x,y)->y.to<=x.from }) { "Overlapping AABB source edits" }
                f.copy(text=edits.fold(f.text) { s,e->s.replaceRange(e.from,e.to,e.replacement) })
            }
            val (now,targetValid)=check(output,b,false,RuleExecution())
            fun sig(r:Result)=r.hits.map { h->h.origin?.uses?.toList() }
            if(!targetValid || now.values.any { g->g.blocked || g.hits.any { it.origin?.escaped!=false } } ||
                old.any { (p,s)->sig(s)!=sig(now.getValue(p)) })
                return held("Target scalar box transform did not rebind to the same closed primitive observations")
            val plans=before.zip(output).filter { (x,y)->x.text!=y.text }
                .map { (x,y)->Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(cohort(root)==before && Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==raw) {
                    "AABB input drift after verification"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            old.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.mark.accept() }
            trace.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Remap scalar native box expansion without changing strategy or result use",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch(e:Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "AABB source proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-scalar-aabb-v1"
        private const val oldType="net.minecraft.util.math.AxisAlignedBB"
        private const val targetType="net.minecraft.world.phys.AABB"
        private val fields=setOf("minX","minY","minZ","maxX","maxY","maxZ")
        private val targetOperations=mapOf("expandTowards" to "expandTowards","inflate" to "inflate")
        private val sourceOperations=targetOperations+mapOf("expand" to "expandTowards","grow" to "inflate")
        private val scalars=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
    }
}
