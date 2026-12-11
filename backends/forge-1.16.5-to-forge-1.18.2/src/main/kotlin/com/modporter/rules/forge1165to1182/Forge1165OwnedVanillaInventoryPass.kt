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

/** Migrate only fresh native local vanilla containers without exposing mutable inventory or stack ownership. */

internal class Forge1165OwnedVanillaInventoryPass(private val marker:Path):Pass {
    override val name="Forge typed owned vanilla inventory"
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
            val stackOwner=if(old)"net.minecraft.item.ItemStack" else "$itemPackage.ItemStack"
            val itemsOwner=if(old)"net.minecraft.item.Items" else "$itemPackage.Items"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val stack=requireNotNull(task.elements.getTypeElement(stackOwner))
            val items=requireNotNull(task.elements.getTypeElement(itemsOwner))
            val item=requireNotNull(task.elements.getTypeElement(itemsOwner.removeSuffix("Items")+"Item"))
            val itemLike=requireNotNull(task.elements.getTypeElement(if(old)"net.minecraft.util.IItemProvider" else "net.minecraft.world.level.ItemLike"))
            require(listOf(native,stack,items,item,itemLike).all { tr.getPath(it)==null })
            val renamed=if(old && native.enclosedElements.any { it.simpleName.contentEquals("getSizeInventory") }) mcp else emptyMap()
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
                data class Origin(val method:MethodTree,val size:Int,val id:Int)
                val locals=linkedMapOf<VariableElement,Origin>()
                val used=mutableSetOf<Origin>()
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
                fun lit(t:Tree?)=(t as? LiteralTree)?.value as? Int
                fun stockValue(path:TreePath,edits:MutableList<Edit>):String? {
                    val c=path.leaf as? NewClassTree ?:return null
                    val m=exact(path,stack) ?:return null
                    if(m.kind!=ElementKind.CONSTRUCTOR || c.classBody!=null || c.enclosingExpression!=null ||
                        c.typeArguments.isNotEmpty() || c.arguments.size!=2 || m.parameters.size!=2 ||
                        !same(m.parameters[0].asType(),itemLike) || m.parameters[1].asType().kind!=TypeKind.INT)return null
                    val n=lit(c.arguments[1])?.takeIf { it in 1..255 }?:return null
                    val select=c.arguments[0] as? MemberSelectTree?:return null
                    val fieldPath=TreePath(path,select)
                    val field=tr.getElement(fieldPath) as? VariableElement ?:return null
                    if(field.enclosingElement!=items || field.simpleName.toString() !in stock ||
                        !field.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        !same(field.asType(),item) || tr.getElement(TreePath(fieldPath,select.expression))!=items)return null
                    if(!bind(c.identifier,stackOwner,"$itemPackage.ItemStack",edits) ||
                        !bind(select.expression,itemsOwner,"$itemPackage.Items",edits))return null
                    return "${field.simpleName}:$n"
                }
                fun scalarUse(p:TreePath):String? {
                    val sp=p.parentPath?:return null
                    val select=sp.leaf as? MemberSelectTree ?:return null
                    val ap=sp.parentPath?:return null
                    val call=ap.leaf as? MethodInvocationTree ?:return null
                    val m=exact(ap,stack) ?:return null
                    if(select.expression!==p.leaf || call.methodSelect!==select || call.arguments.isNotEmpty() ||
                        call.typeArguments.isNotEmpty() || m.parameters.isNotEmpty())return null
                    val n=m.simpleName.toString()
                    return n.takeIf {
                        it=="getCount" && m.returnType.kind==TypeKind.INT || it=="isEmpty" && m.returnType.kind==TypeKind.BOOLEAN
                    }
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
                        if(t.isStatic && listOf(owner,stackOwner,itemsOwner).any { n.startsWith("$it.") }) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        if(!t.isStatic && old && n in setOf(owner,stackOwner,itemsOwner)) {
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
                            val c=t.initializer as? NewClassTree
                            val ctor=c?.let { exact(TreePath(p,it),native) }
                            val method=method(p)
                            val size=lit(c?.arguments?.singleOrNull())?.takeIf { it in 0..64 }
                            val edits=mutableListOf<Edit>()
                            if(v==null || v.kind!=ElementKind.LOCAL_VARIABLE || c==null || c.classBody!=null ||
                                c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                                ctor?.kind!=ElementKind.CONSTRUCTOR || ctor.parameters.singleOrNull()?.asType()?.kind!=TypeKind.INT ||
                                method==null || size==null || !bind(t.type,owner,targetType,edits) || !bind(c.identifier,owner,targetType,edits)) {
                                hits.add(Hit(mark(t),null,emptyList()))
                            } else {
                                val o=Origin(method,size,locals.size)
                                locals[v]=o
                                hits.add(Hit(mark(t),"local:${o.id}:$size",edits))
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
                                    val bounds=lit(t.arguments.firstOrNull())?.takeIf { it in 0 until o.size }
                                    val kinds=elem.parameters.map { it.asType().kind }
                                    val standalone=(p.parentPath?.leaf as? ExpressionStatementTree)?.expression===t
                                    val mode=when(op) {
                                        "getContainerSize","isEmpty" -> {
                                            val k=if(op=="isEmpty")TypeKind.BOOLEAN else TypeKind.INT
                                            if(kinds.isNotEmpty() || elem.returnType.kind!=k)return null
                                            op
                                        }
                                        "clearContent" -> {
                                            if(kinds.isNotEmpty() || elem.returnType.kind!=TypeKind.VOID || !standalone)return null
                                            op
                                        }
                                        "setItem" -> {
                                            if(bounds==null || kinds.size!=2 || kinds.first()!=TypeKind.INT ||
                                                !same(elem.parameters[1].asType(),stack) || elem.returnType.kind!=TypeKind.VOID || !standalone)return null
                                            val value=stockValue(TreePath(p,t.arguments[1]),edits)?:return null
                                            "$op:$bounds:$value"
                                        }
                                        "getItem","removeItemNoUpdate","removeItem" -> {
                                            if(bounds==null || !same(elem.returnType,stack) ||
                                                kinds!=(if(op=="removeItem")listOf(TypeKind.INT,TypeKind.INT) else listOf(TypeKind.INT)))return null
                                            val n=if(op=="removeItem")lit(t.arguments[1])?.takeIf { it in 1..64 }?:return null else 0
                                            val obs=scalarUse(p)?:return null
                                            "$op:$bounds:$n:$obs"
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
                    override fun visitNewClass(t:NewClassTree,x:Unit) {
                        if((tr.getElement(currentPath) as? ExecutableElement)?.enclosingElement==native &&
                            (currentPath.parentPath?.leaf as? VariableTree)?.initializer!==t) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitNewClass(t,x)
                    }
                }.scan(u,Unit)
                if(locals.values.any { it !in used })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in locals || e==native || e==stack || e==items) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned-vanilla-inventory source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned-vanilla-inventory source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected owned-vanilla-inventory profile and two independently pinned stock SDKs" }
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
                return held("Vanilla inventory requires fresh native locals, literal valid slots, native stock stacks and immediate scalar reads; public or borrowed inventory, callbacks and unknown bounds stay held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end<=x.start && x.start!=y.start }) { "Overlapping owned vanilla inventory source edits" }
                file.copy(text=edits.fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } != b.getValue(p).hits.map { it.constant } })
                return held("Emitted vanilla inventory did not rebind to the same bounded local slots and native operation order")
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
                Change(it.path,1,"Rebind fresh native vanilla inventory while retaining exact slot reads, writes, native count/clamp and clear",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned-vanilla-inventory proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-vanilla-inventory-v1"
        private const val oldType="net.minecraft.inventory.Inventory"
        private const val targetType="net.minecraft.world.SimpleContainer"
        private const val itemPackage="net.minecraft.world.item"
        private val stock=setOf("PAPER","BUCKET","IRON_SWORD")
        private val mcp=mapOf(
            "getSizeInventory" to "getContainerSize","setInventorySlotContents" to "setItem",
            "getStackInSlot" to "getItem","decrStackSize" to "removeItem",
            "removeStackFromSlot" to "removeItemNoUpdate","clear" to "clearContent",
        )
    }
}
