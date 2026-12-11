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

/** Preserve stock Fluid family comparison, not object or FluidStack identity. */
internal class Forge1165FluidFamilyPass(private val marker:Path):Pass {
    override val name="Forge typed closed native fluid family comparison"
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
            val stackName="net.minecraftforge.fluids.FluidStack"
            val fluidName=if(old)"net.minecraft.fluid.Fluid" else "net.minecraft.world.level.material.Fluid"
            val stockName=if(old)"net.minecraft.fluid.Fluids" else "net.minecraft.world.level.material.Fluids"
            val stack=requireNotNull(task.elements.getTypeElement(stackName))
            val fluid=requireNotNull(task.elements.getTypeElement(fluidName))
            val flowing=requireNotNull(task.elements.getTypeElement(fluidName.substringBeforeLast('.')+".FlowingFluid"))
            val stock=requireNotNull(task.elements.getTypeElement(stockName))
            require(listOf(stack,fluid,flowing,stock).all{tr.getPath(it)==null} && task.types.isSubtype(flowing.asType(),fluid.asType()))
            val moved=setOf(stock,fluid,flowing)
            val destinations=mapOf(stockName to "net.minecraft.world.level.material.Fluids")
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
                fun stockFluid(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val field=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    if(e.enclosingElement!=stock || e.kind!=ElementKind.FIELD ||
                        !(same(e.asType(),flowing) || same(e.asType(),fluid)) ||
                        e.simpleName.toString() !in fluids ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        tr.getPath(e)!=null || tr.getElement(TreePath(p,field.expression))!=stock)return null
                    val q=qualify(field.expression,stockName) ?:return null
                    return Known(listOf(field)+q.nodes,q.edits,"stock:"+e.simpleName)
                }
                fun exactFluid(p0:TreePath):Known? {
                    stockFluid(p0)?.let { return it }
                    val p=unwrap(p0)
                    val call=p.leaf as? MethodInvocationTree ?:return null
                    val select=call.methodSelect as? MemberSelectTree ?:return null
                    val get=executable(p,stack) ?:return null
                    if(!select.identifier.contentEquals("getFluid") || Modifier.FINAL !in get.modifiers ||
                        Modifier.STATIC in get.modifiers || call.arguments.isNotEmpty() || call.typeArguments.isNotEmpty() ||
                        get.parameters.isNotEmpty() || !same(get.returnType,fluid))return null
                    val n=unwrap(TreePath(TreePath(p,select),select.expression))
                    val create=n.leaf as? NewClassTree ?:return null
                    val m=executable(n,stack) ?:return null
                    if(m.kind!=ElementKind.CONSTRUCTOR || m.parameters.size!=2 ||
                        !same(m.parameters[0].asType(),fluid) || m.parameters[1].asType().kind!=TypeKind.INT ||
                        create.arguments.size!=2 || create.typeArguments.isNotEmpty() || create.classBody!=null ||
                        create.enclosingExpression!=null)return null
                    val amount=(unwrap(TreePath(n,create.arguments[1])).leaf as? LiteralTree)?.value as? Int ?:return null
                    if(amount<1)return null
                    return stockFluid(TreePath(n,create.arguments[0]))?.let {
                        it.copy(shape=it.shape+"|stack:$amount")
                    }
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    if(c.typeArguments.isNotEmpty() || c.arguments.size!=1 || t.identifier.toString() !in selectors)return null
                    val m=executable(p,fluid) ?:return null
                    if(Modifier.STATIC in m.modifiers || m.parameters.size!=1 ||
                        !same(m.parameters[0].asType(),fluid) || m.returnType.kind!=TypeKind.BOOLEAN ||
                        (!old && !m.simpleName.contentEquals("isSame")))return null
                    val lhs=exactFluid(TreePath(TreePath(p,t),t.expression)) ?:return null
                    val rhsPath=TreePath(p,c.arguments.single())
                    val rhs=if(unwrap(rhsPath).leaf.kind==Tree.Kind.NULL_LITERAL)
                        Known(emptyList(),emptyList(),"null")
                    else exactFluid(rhsPath) ?:return null
                    val rename=if(old && t.identifier.contentEquals("isEquivalentTo")) {
                        val r=span(t) ?:return null
                        val end=r.last+1
                        val start=end-"isEquivalentTo".length
                        if(start<r.first || f.text.substring(start,end)!="isEquivalentTo")return null
                        listOf(Edit(start,end,"isSame"))
                    } else emptyList()
                    return Known(lhs.nodes+rhs.nodes,lhs.edits+rhs.edits+rename,lhs.shape+"|family|"+rhs.shape)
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
                            } else if(s.identifier.toString() in selectors && tr.getElement(currentPath)?.enclosingElement==fluid) {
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
                        scanned.firstOrNull { it.leaf.toString()==stockName }?.leaf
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
            require(parts.size==3 && parts[0]==profile) { "Expected fluid-family profile and two independently pinned stock SDKs" }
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
                return held("Fluid family comparison requires fixed authenticated stock Fluid values or fresh exact positive stacks; borrowed, overridden or other registry receivers are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping fluid-family source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted Fluid comparison did not rebind to exact target stock family observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Fluid family proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move a closed stock fluid family comparison without conflating flowing/source, stack tag or object equality",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed fluid-family proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-fluid-family-v1"
        private val fluids=setOf("WATER","LAVA","FLOWING_WATER","FLOWING_LAVA","EMPTY")
        private val selectors=setOf("isEquivalentTo","isSame")
    }
}
