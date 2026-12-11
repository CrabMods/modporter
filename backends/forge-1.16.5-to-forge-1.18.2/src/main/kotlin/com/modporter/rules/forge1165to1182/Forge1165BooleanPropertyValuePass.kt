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

/** Move a stock BooleanProperty value observation only while its own factory origin is closed. */
internal class Forge1165BooleanPropertyValuePass(private val marker:Path):Pass {
    override val name="Forge typed BooleanProperty value"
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
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val d=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val native=task.elements.getTypeElement(owner)
            require(native!=null && native.kind==ElementKind.CLASS && tr.getPath(native)==null)
            val plans=linkedMapOf<Path,Result>()
            val fields=linkedMapOf<VariableElement,Pair<TreePath,VariableTree>>()
            fun pGet(p:TreePath,t:Tree):TreePath=TreePath(p,t)
            fun isNative(t:TreePath):Boolean=tr.getElement(t)==native
            fun factory(p:TreePath):Pair<MethodInvocationTree,MemberSelectTree>? {
                val t=p.leaf as? MethodInvocationTree ?: return null
                val sel=t.methodSelect as? MemberSelectTree ?:return null
                val sp=pGet(p,sel)
                val m=tr.getElement(sp) as? ExecutableElement ?:return null
                if(m.enclosingElement!=native || !m.simpleName.contentEquals("create") ||
                    !m.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
                    m.parameters.size!=1 || qn(m.parameters[0].asType())!="java.lang.String" ||
                    qn(m.returnType)!=owner || t.arguments.size!=1 || t.typeArguments.isNotEmpty() ||
                    !isNative(pGet(sp,sel.expression)))return null
                return t to sel
            }
            for(u in units)object:TreePathScanner<Unit,Unit>() {
                override fun visitVariable(t:VariableTree,x:Unit) {
                    val p=currentPath
                    val e=tr.getElement(p) as? VariableElement
                    if(e?.kind==ElementKind.FIELD && qn(e.asType())==owner &&
                        e.modifiers.containsAll(setOf(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) &&
                        t.initializer?.let { factory(pGet(p,it)) }!=null)fields[e]=p to t
                    super.visitVariable(t,x)
                }
            }.scan(u,Unit)
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val declared=mutableListOf<Edit>()
                val parameterized=mutableListOf<TreePath>()
                val types=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val refs=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun qualify(t:Tree,edits:MutableList<Edit>):Boolean {
                    val r=span(t) ?:return false
                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return false
                    types.add(t)
                    if(old)edits.add(Edit(r.first,r.last+1,targetType))
                    return true
                }
                fun terminal(p:TreePath,ownerName:String,name:String):Boolean {
                    val pp=p.parentPath ?:return false
                    val select=pp.leaf as? MemberSelectTree ?:return false
                    if(select.expression!==p.leaf || !select.identifier.contentEquals(name))return false
                    val invPath=pp.parentPath ?:return false
                    val inv=invPath.leaf as? MethodInvocationTree ?:return false
                    val m=tr.getElement(pp) as? ExecutableElement ?:return false
                    return inv.methodSelect===select && inv.arguments.isEmpty() && inv.typeArguments.isEmpty() &&
                        m.parameters.isEmpty() && m.enclosingElement.let { (it as? TypeElement)?.qualifiedName?.toString() }==ownerName
                }
                fun observed(p:TreePath,t:MethodInvocationTree,m:ExecutableElement):Pair<String,String>? {
                    val n=m.simpleName.toString()
                    val type=qn(m.returnType)
                    val params=m.parameters.map { qn(it.asType()) }
                    val args=t.arguments
                    if(m.enclosingElement==native && Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers) {
                        val parent=p.parentPath?.leaf
                        if(n in setOf("getAllowedValues","getPossibleValues") && type=="java.util.Collection" && args.isEmpty() &&
                            ((parent is EnhancedForLoopTree && parent.expression===t) || terminal(p,"java.util.Collection","size")))
                            return "values" to "getPossibleValues"
                        if(n in setOf("parseValue","getValue") && params==listOf("java.lang.String") && args.size==1 &&
                            type=="java.util.Optional" && terminal(p,"java.util.Optional","isPresent")) 
                            return "parse" to "getValue"
                        if(n=="getName" && params==listOf("java.lang.Boolean") && args.size==1 && type=="java.lang.String") {
                            val a=args[0]
                            val known=if(a is LiteralTree) a.value is Boolean else
                                (tr.getElement(pGet(p,a)) as? VariableElement)?.let {
                                    (it.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.lang.Boolean")==true &&
                                        it.simpleName.toString() in setOf("TRUE","FALSE")
                                }==true
                            if(known)return "name" to "getName"
                        }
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
                        val e=tr.getElement(currentPath) as? VariableElement
                        if(e in fields) {
                            val k= requireNotNull(e)
                            val (p,v)=fields.getValue(k)
                            val init= requireNotNull(v.initializer)
                            val (_,factory)=requireNotNull(factory(pGet(p,init)))
                            if(!qualify(v.type,declared) || !qualify(factory.expression,declared))
                                blocked=true
                            hits.add(Hit(mark(t),"field:"+ k.simpleName,emptyList()))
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
                        if(!t.isStatic && v==owner) {
                            if(old) {
                                val r=span(t)
                                if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;")))blocked=true
                                else imports.add(Edit(r.first,r.last+1,""))
                            }
                        }
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList())); blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null && factory(p)==null && qn(tr.getTypeMirror(pGet(pGet(p,sel),sel.expression)))==owner) {
                            val sp=pGet(p,sel)
                            val rp=pGet(sp,sel.expression)
                            val m=tr.getElement(sp) as? ExecutableElement
                            val ob=m?.let { observed(p,t,it) }
                            val e=tr.getElement(rp)
                            val fresh=factory(rp)
                            val source=if(e is VariableElement && e in fields && sel.expression.kind==Tree.Kind.IDENTIFIER) "field" else
                                if(fresh!=null) "create" else null
                            val edits=mutableListOf<Edit>()
                            val rr=span(sel)
                            val rn=rr?.let { it.last + 1 - sel.identifier.length }
                            if(source!=null && ob!=null && rn!=null && rn>=rr.first &&
                                f.text.substring(rn,rr.last+1)==sel.identifier.toString() &&
                                (fresh==null || qualify(fresh.second.expression,edits))) {
                                if(old && ob.second!=sel.identifier.toString())edits.add(Edit(rn,rr.last+1,ob.second))
                                refs.add(sel.expression)
                                hits.add(Hit(mark(t),source+":"+ob.first,edits))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        parameterized.add(currentPath)
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        parameterized.add(currentPath)
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in parameterized) {
                    val e=tr.getElement(p)
                    if((e==native && p.leaf !in types) || (e is VariableElement && e in fields && p.leaf !in refs)) {
                        blocked=true; hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                plans[f.file]=Result(hits,imports+declared,blocked)
            }
            return plans to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production boolean-property-value source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production boolean-property-value source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected boolean-property-value profile and two independently pinned stock SDKs" }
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
                return held("BooleanProperty requires a closed stock factory and a nonescaping exact value observation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping boolean-property-value source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted BooleanProperty did not rebind to the same closed target observation")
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
                Change(it.path,1,"Rebind stock BooleanProperty without changing native value semantics",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed boolean-property-value proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-boolean-property-value-v1"
        private const val oldType="net.minecraft.state.BooleanProperty"
        private const val targetType="net.minecraft.world.level.block.state.properties.BooleanProperty"
    }
}
