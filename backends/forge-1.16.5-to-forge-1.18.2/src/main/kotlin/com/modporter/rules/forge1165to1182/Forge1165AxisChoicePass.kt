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

/** Preserve bounded native Direction.Axis numeric selection and names. */
internal class Forge1165AxisChoicePass(private val marker:Path):Pass {
    override val name="Forge typed closed native axis choice"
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
            val owner=if(old)"net.minecraft.util.Direction" else "net.minecraft.core.Direction"
            val target="net.minecraft.core.Direction"
            val dir=requireNotNull(task.elements.getTypeElement(owner))
            val axis=requireNotNull(task.elements.getTypeElement(owner+".Axis"))
            val moved=setOf(dir,axis)
            val destinations=mapOf(owner to target,(owner+".Axis") to (target+".Axis"))
            require(moved.all{tr.getPath(it)==null})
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
                data class Known(val nodes: List<Tree>, val edits: List<Edit>, val shape: String)
                fun qualify(tree:Tree, from:String):Known? {
                    val r=span(tree) ?:return null
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return null
                    val to=destinations.getValue(from)
                    return Known(listOf(tree),if(old)listOf(Edit(r.first,r.last+1,to))else emptyList(),"")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    return m.takeIf { it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs &&
                        it.typeParameters.isEmpty() && tr.getPath(it)==null }
                }
                fun same(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(m,e.asType())
                fun unwrap(p:TreePath):TreePath {
                    var r=p
                    while(r.leaf is ParenthesizedTree)r=TreePath(r,(r.leaf as ParenthesizedTree).expression)
                    return r
                }
                fun qualifier(p:TreePath):Known? {
                    if(tr.getElement(p)!=axis)return null
                    val area=span(p.leaf) ?:return null
                    if(f.text.substring(area) !in setOf("Axis","Direction.Axis",owner+".Axis"))return null
                    val nodes=mutableListOf(p.leaf)
                    val s=p.leaf as? MemberSelectTree
                    if(s!=null) {
                        if(tr.getElement(TreePath(p,s.expression))!=dir)return null
                        nodes.add(s.expression)
                    }
                    return Known(nodes,if(old)listOf(Edit(area.first,area.last+1,target+".Axis"))else emptyList(),"")
                }
                fun checkedAxis(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val s=p.leaf as? MemberSelectTree
                    if(s!=null) {
                        val e=tr.getElement(p) as? VariableElement ?:return null
                        if(e.enclosingElement!=axis || e.kind!=ElementKind.ENUM_CONSTANT || tr.getPath(e)!=null ||
                            e.simpleName.toString() !in setOf("X","Y","Z") || !same(e.asType(),axis))return null
                        val q=qualifier(TreePath(p,s.expression)) ?:return null
                        return Known(listOf(s)+q.nodes,q.edits,"enum:"+e.simpleName)
                    }
                    val call=p.leaf as? MethodInvocationTree ?:return null
                    val ms=call.methodSelect as? MemberSelectTree ?:return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    if(call.typeArguments.isNotEmpty() || !same(m.returnType,axis))return null
                    val receiver=TreePath(TreePath(p,ms),ms.expression)
                    if(m.enclosingElement==axis && ms.identifier.contentEquals("byName")) {
                        if(executable(p,axis)==null || Modifier.STATIC !in m.modifiers || m.parameters.size!=1 ||
                            m.parameters.single().asType().toString()!="java.lang.String" || call.arguments.size!=1)return null
                        val name=((unwrap(TreePath(p,call.arguments.single())).leaf as? LiteralTree)?.value as? String) ?:return null
                        if(name !in setOf("x","y","z","X","Y","Z"))return null
                        val q=qualifier(receiver) ?:return null
                        return q.copy(shape="named:"+name)
                    }
                    if(m.enclosingElement!=dir || !ms.identifier.contentEquals("getAxis") || executable(p,dir)==null ||
                        Modifier.STATIC in m.modifiers || m.parameters.isNotEmpty() || call.arguments.isNotEmpty())return null
                    val rr=unwrap(receiver)
                    val field=rr.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(rr) as? VariableElement ?:return null
                    if(e.enclosingElement!=dir || e.kind!=ElementKind.ENUM_CONSTANT || tr.getPath(e)!=null ||
                        e.simpleName.toString() !in directions || !same(e.asType(),dir) ||
                        tr.getElement(TreePath(rr,field.expression))!=dir)return null
                    val q=qualify(field.expression,owner) ?:return null
                    return Known(listOf(field)+q.nodes,q.edits,"direction:"+e.simpleName)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    if(c.typeArguments.isNotEmpty())return null
                    val m=executable(p,axis) ?:return null
                    if(Modifier.STATIC in m.modifiers)return null
                    val oldName=t.identifier.toString()
                    val dst=when(oldName) {
                        "getCoordinate","choose" -> "choose"
                        "getName2","getName" -> "getName"
                        "getString","getSerializedName" -> "getSerializedName"
                        "isHorizontal","isVertical" -> oldName
                        else ->return null
                    }
                    if(!old && oldName!=dst)return null
                    val fingerprint=when(dst) {
                        "choose" -> {
                            val params=m.parameters.map { it.asType().kind }
                            val k=m.returnType.kind
                            if(k !in setOf(TypeKind.INT,TypeKind.DOUBLE) || params!=List(3){k} ||
                                c.arguments.map { tr.getTypeMirror(TreePath(p,it))?.kind }!=params)return null
                            k.toString()
                        }
                        "isVertical","isHorizontal" -> {
                            if(m.returnType.kind!=TypeKind.BOOLEAN || m.parameters.isNotEmpty() || c.arguments.isNotEmpty())return null
                            "boolean"
                        }
                        else -> {
                            if(m.returnType.toString()!="java.lang.String" || m.parameters.isNotEmpty() || c.arguments.isNotEmpty())return null
                            "String"
                        }
                    }
                    val rr=checkedAxis(TreePath(TreePath(p,t),t.expression)) ?:return null
                    val rename=if(old && oldName!=dst) {
                        val r=span(t) ?:return null
                        val i=r.last+1-oldName.length
                        if(i<r.first || f.text.substring(i,r.last+1)!=oldName)return null
                        listOf(Edit(i,r.last+1,dst))
                    } else emptyList()
                    return rr.copy(edits=rr.edits+rename,shape=rr.shape+"|$dst:$fingerprint")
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
                        if(!t.isStatic && old && n in destinations.keys) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && destinations.keys.any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val found=terminal(currentPath,t,s)
                            if(found!=null) {
                                found.nodes.forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),found.shape,found.edits))
                            } else if(s.identifier.toString() in selectors && tr.getElement(currentPath)?.enclosingElement==axis) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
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
                    if((e in moved || e is VariableElement && e.enclosingElement in moved) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in destinations.keys } ?:
                        scanned.firstOrNull { it.leaf.toString() in destinations.keys }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production fluid-stack-nbt source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production fluid-stack-nbt source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "FluidStack NBT cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected exact axis-choice profile and two independently pinned stock SDKs" }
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
                return held("Axis choice requires a fixed native enum, known literal lookup or known Direction axis and exact primitive widths; nullable, borrowed, boxing and open enum uses are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping axis-choice source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted axis choice did not rebind to an exact native overload and enum role")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Axis choice proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move exact stock axis choices without replacing original primitive evaluation, enum roles or name serialization",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed axis-choice proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-axis-choice-v1"
        private val directions=setOf("UP","DOWN","NORTH","SOUTH","EAST","WEST")
        private val selectors=setOf("getCoordinate","choose","getName2","getName","getString","getSerializedName","isHorizontal","isVertical")
    }
}
