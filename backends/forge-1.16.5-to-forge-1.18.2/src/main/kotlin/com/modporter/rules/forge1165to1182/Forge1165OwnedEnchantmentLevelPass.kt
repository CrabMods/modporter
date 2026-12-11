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

/** Rebind the native item enchantment level lookup for owned stock stacks without changing raw levels, clamps, or external callbacks. */

internal class Forge1165OwnedEnchantmentLevelPass(private val marker:Path):Pass {
    override val name="Forge typed owned enchantment level"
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
            val itemPkg=if(old)"net.minecraft.item" else targetItemPkg
            val ownerPkg=owner.substringBeforeLast('.')
            val stack=requireNotNull(task.elements.getTypeElement("$itemPkg.ItemStack"))
            val items=requireNotNull(task.elements.getTypeElement("$itemPkg.Items"))
            val item=requireNotNull(task.elements.getTypeElement("$itemPkg.Item"))
            val itemLike=requireNotNull(task.elements.getTypeElement(if(old)"net.minecraft.util.IItemProvider" else "net.minecraft.world.level.ItemLike"))
            val helper=requireNotNull(task.elements.getTypeElement(owner))
            val enchantments=requireNotNull(task.elements.getTypeElement("$ownerPkg.Enchantments"))
            val enchantment=requireNotNull(task.elements.getTypeElement("$ownerPkg.Enchantment"))
            require(Modifier.FINAL in stack.modifiers &&
                listOf(stack,items,item,itemLike,helper,enchantments,enchantment).all { tr.getPath(it)==null })
            val mcpDialect=old && stack.enclosedElements.any { it.simpleName.contentEquals("addEnchantment") }
            val queryName=if(mcpDialect)"getEnchantmentLevel" else "getItemEnchantmentLevel"
            val writeName=if(mcpDialect)"addEnchantment" else "enchant"
            fun same(t:javax.lang.model.type.TypeMirror?,e:TypeElement)=t!=null && task.types.isSameType(t,e.asType())
            fun exact(t:TreePath,e:TypeElement):ExecutableElement?=(tr.getElement(t) as? ExecutableElement)?.takeIf {
                it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && it.typeParameters.isEmpty() &&
                    !it.isVarArgs && tr.getPath(it)==null
            }
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val positions=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                data class Origin(val method:MethodTree,val id:Int)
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
                fun nativeField(p:TreePath,holder:TypeElement,kind:TypeElement):Pair<MemberSelectTree,VariableElement>? {
                    val s=p.leaf as? MemberSelectTree ?:return null
                    val f=tr.getElement(p) as? VariableElement ?:return null
                    return (s to f).takeIf {
                        f.kind==ElementKind.FIELD && f.enclosingElement==holder && same(f.asType(),kind) &&
                            tr.getElement(TreePath(p,s.expression))==holder &&
                            f.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                    }
                }
                fun rename(t:MemberSelectTree,from:String,to:String,edits:MutableList<Edit>):Boolean {
                    if(!old || from==to)return true
                    val span=span(t)?:return false
                    if(!f.text.substring(span).endsWith(".$from"))return false
                    edits.add(Edit(span.last+1-from.length,span.last+1,to))
                    return true
                }
                fun knownEnchantment(p:TreePath,edits:MutableList<Edit>):String? {
                    val (sel,field)=nativeField(p,enchantments,enchantment)?:return null
                    val name=field.simpleName.toString()
                    val target=if(mcpDialect)mcp[name] else name.takeIf { it in mcp.values }
                    if(target==null || !bind(sel.expression,"$ownerPkg.Enchantments","$targetEnchPkg.Enchantments",edits) ||
                        !rename(sel,name,target,edits))return null
                    return target
                }
                fun fresh(p:TreePath,edits:MutableList<Edit>):String? {
                    val c=p.leaf as? NewClassTree ?:return null
                    val ctor=exact(p,stack) ?:return null
                    if(ctor.kind!=ElementKind.CONSTRUCTOR || c.classBody!=null || c.enclosingExpression!=null ||
                        c.typeArguments.isNotEmpty() || c.arguments.size !in 1..2 || ctor.parameters.size!=c.arguments.size ||
                        !same(ctor.parameters[0].asType(),itemLike))return null
                    val n=if(c.arguments.size==2) {
                        if(ctor.parameters[1].asType().kind!=TypeKind.INT)return null
                        ((c.arguments[1] as? LiteralTree)?.value as? Int)?.takeIf { it in 1..64 }?:return null
                    }else 1
                    val (sel,field)=nativeField(TreePath(p,c.arguments.first()),items,item)?:return null
                    if(field.simpleName.toString() !in stock ||
                        !bind(c.identifier,"$itemPkg.ItemStack","$targetItemPkg.ItemStack",edits) ||
                        !bind(sel.expression,"$itemPkg.Items","$targetItemPkg.Items",edits))return null
                    return "${field.simpleName}:$n"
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
                        if(t.isStatic && listOf(owner,"$ownerPkg.Enchantments","$itemPkg.ItemStack","$itemPkg.Items").any { n.startsWith("$it.") }) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        }
                        if(!t.isStatic && old && n in setOf(owner,"$ownerPkg.Enchantments","$itemPkg.ItemStack","$itemPkg.Items")) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        val p=currentPath
                        if(t.name.contentEquals("net"))blocked=true
                        val v=tr.getElement(p) as? VariableElement
                        if(same(v?.asType(),stack)) {
                            val method=method(p)
                            val edits=mutableListOf<Edit>()
                            val initial=t.initializer?.let { fresh(TreePath(p,it),edits) }
                            if(v==null || v.kind!=ElementKind.LOCAL_VARIABLE || method==null || initial==null ||
                                !bind(t.type,"$itemPkg.ItemStack","$targetItemPkg.ItemStack",edits)) {
                                hits.add(Hit(mark(t),null,emptyList()))
                            } else {
                                val o=Origin(method,locals.size)
                                locals[v]=o
                                hits.add(Hit(mark(t),"local:${o.id}:$initial",edits))
                            }
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val q=TreePath(TreePath(p,sel),sel.expression)
                            val recv=locals[tr.getElement(q)]
                            val actual=tr.getElement(p) as? ExecutableElement
                            if(actual?.enclosingElement==helper || tr.getElement(q)==helper || recv!=null) {
                                val edits=mutableListOf<Edit>()
                                fun observe():String? {
                                    if(t.typeArguments.isNotEmpty())return null
                                    if(actual?.enclosingElement==helper) {
                                        val h=exact(p,helper)?:return null
                                        if(tr.getElement(q)!=helper || Modifier.STATIC !in h.modifiers ||
                                            !h.simpleName.contentEquals(queryName) || h.parameters.size!=2 ||
                                            !same(h.parameters[0].asType(),enchantment) || !same(h.parameters[1].asType(),stack) ||
                                            h.returnType.kind!=TypeKind.INT || t.arguments.size!=2)return null
                                        val key=knownEnchantment(TreePath(p,t.arguments[0]),edits)?:return null
                                        val arg=t.arguments[1]
                                        val ap=TreePath(p,arg)
                                        val o=locals[tr.getElement(ap)]
                                        val input=if(o!=null && arg is IdentifierTree && method(p)===o.method) {
                                            allowed.add(arg);used.add(o);"owned:${o.id}"
                                        } else fresh(ap,edits)?:return null
                                        if(!bind(sel.expression,owner,targetType,edits) ||
                                            !rename(sel,queryName,"getItemEnchantmentLevel",edits))return null
                                        return "query:$key:$input"
                                    }
                                    val s=exact(p,stack)?:return null
                                    if(recv==null || sel.expression !is IdentifierTree || method(p)!==recv.method ||
                                        Modifier.STATIC in s.modifiers)return null
                                    val op=s.simpleName.toString()
                                    val result=when(op) {
                                        "isEmpty" -> if(t.arguments.isEmpty() && s.parameters.isEmpty() &&
                                            s.returnType.kind==TypeKind.BOOLEAN) "empty:${recv.id}" else return null
                                        writeName -> {
                                            if(t.arguments.size!=2 || s.parameters.size!=2 ||
                                                !same(s.parameters[0].asType(),enchantment) || s.parameters[1].asType().kind!=TypeKind.INT ||
                                                s.returnType.kind!=TypeKind.VOID || (p.parentPath?.leaf as? ExpressionStatementTree)?.expression!==t)
                                                return null
                                            val n=((t.arguments[1] as? LiteralTree)?.value as? Int)?.takeIf { it in 0..255 }?:return null
                                            val key=knownEnchantment(TreePath(p,t.arguments[0]),edits)?:return null
                                            if(!rename(sel,writeName,"enchant",edits))return null
                                            "write:${recv.id}:$key:$n"
                                        }
                                        else -> return null
                                    }
                                    allowed.add(sel.expression);used.add(recv)
                                    return result
                                }
                                val h=observe()
                                hits.add(Hit(mark(t),h,if(h==null)emptyList() else edits))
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
                    if((e in locals || e==helper || e==enchantments || e==enchantment || e==stack || e==items) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned-enchantment-level source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned-enchantment-level source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected owned-enchantment-level profile and two independently pinned stock SDKs" }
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
                return held("Enchantment lookup requires stock native enchantments and a fresh nonescaping local stack; nulls, borrowed stacks, generic interfaces and custom tags stay held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end<=x.start && x.start!=y.start }) { "Overlapping owned enchantment level source edits" }
                file.copy(text=edits.fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } != b.getValue(p).hits.map { it.constant } })
                return held("Emitted enchantment lookup did not rebind to the same native role, stack and wire-level operation")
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
                Change(it.path,1,"Rebind exact native item enchantment lookup without changing registry identity, signed stored byte or level clamp",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned-enchantment-level proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-enchantment-level-v1"
        private const val oldType="net.minecraft.enchantment.EnchantmentHelper"
        private const val targetEnchPkg="net.minecraft.world.item.enchantment"
        private const val targetType="$targetEnchPkg.EnchantmentHelper"
        private const val targetItemPkg="net.minecraft.world.item"
        private val stock=setOf("IRON_HELMET","PAPER","ENCHANTED_BOOK","BOW","IRON_PICKAXE")
        private val mcp=mapOf(
            "RESPIRATION" to "RESPIRATION","UNBREAKING" to "UNBREAKING",
            "FORTUNE" to "BLOCK_FORTUNE","POWER" to "POWER_ARROWS","PUNCH" to "PUNCH_ARROWS",
            "FLAME" to "FLAMING_ARROWS","INFINITY" to "INFINITY_ARROWS",
        )
    }
}
