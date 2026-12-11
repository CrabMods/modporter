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
import javax.lang.model.type.DeclaredType
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Preserve registry namespace, admitted ResourceKey roles, and native interned-key observations. */
internal class Forge1165NativeRegistryKeyPass(private val marker:Path):Pass {
    override val name="Forge typed closed native registry keys"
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
            val registryName=if(old)"net.minecraft.util.registry.Registry" else "net.minecraft.core.Registry"
            val idName=if(old)"net.minecraft.util.ResourceLocation" else "net.minecraft.resources.ResourceLocation"
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val reg=requireNotNull(task.elements.getTypeElement(registryName))
            val id=requireNotNull(task.elements.getTypeElement(idName))
            val keys=requireNotNull(task.elements.getTypeElement("net.minecraftforge.registries.ForgeRegistries.Keys"))
            val moved=setOf(native,reg,id)
            require((moved+keys).all { tr.getPath(it)==null })
            val legacy=old && native.enclosedElements.any{it.simpleName.contentEquals("getOrCreateKey")}
            val create=if(legacy)"getOrCreateKey" else "create"
            val where=if(legacy)"getLocation" else "location"
            val parent=if(legacy)"isParent" else "isFor"
            val fromTo=mapOf(owner to targetType,registryName to "net.minecraft.core.Registry",idName to "net.minecraft.resources.ResourceLocation")
            val oldFields=mapOf("WORLD_KEY" to "DIMENSION_REGISTRY","BIOME_KEY" to "BIOME_REGISTRY",
                "DIMENSION_TYPE_KEY" to "DIMENSION_TYPE_REGISTRY")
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
                    val r=span(tree)?:return null
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return null
                    return Known(listOf(tree),if(old)listOf(Edit(r.first,r.last+1,fromTo.getValue(from)))else emptyList(),"")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement?:return null
                    return m.takeIf{it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs && tr.getPath(it)==null}
                }
                fun erases(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(task.types.erasure(m),task.types.erasure(e.asType()))
                fun unwrap(p:TreePath):TreePath {
                    var r=p
                    while(r.leaf is ParenthesizedTree)r=TreePath(r,(r.leaf as ParenthesizedTree).expression)
                    return r
                }
                fun renamed(t:MemberSelectTree,from:String,to:String):List<Edit>? {
                    val r=span(t)?:return null
                    if(!f.text.substring(r).endsWith("."+from))return null
                    return if(old && from!=to)listOf(Edit(r.last+1-from.length,r.last+1,to))else emptyList()
                }
                fun registry(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree?:return null
                    val e=tr.getElement(p) as? VariableElement?:return null
                    val field=e.simpleName.toString()
                    if(e.kind!=ElementKind.FIELD || !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        tr.getPath(e)!=null || !erases(e.asType(),native))return null
                    val registryType=(e.asType() as? DeclaredType)?.typeArguments?.singleOrNull() as? DeclaredType ?:return null
                    if(!erases(registryType,reg))return null
                    val name=when(e.enclosingElement) {
                        reg -> (if(legacy)oldFields[field] else field.takeIf { it in oldFields.values }) ?:return null
                        keys -> if(field=="BIOMES")"BIOME_REGISTRY" else return null
                        else -> return null
                    }
                    val expected=when(name) {
                        "DIMENSION_REGISTRY" -> if(old)"net.minecraft.world.World" else "net.minecraft.world.level.Level"
                        "BIOME_REGISTRY" -> if(old)"net.minecraft.world.biome.Biome" else "net.minecraft.world.level.biome.Biome"
                        "DIMENSION_TYPE_REGISTRY" -> if(old)"net.minecraft.world.DimensionType" else "net.minecraft.world.level.dimension.DimensionType"
                        else -> return null
                    }
                    if(registryType.typeArguments.singleOrNull()?.toString()!=expected)return null
                    if(tr.getElement(TreePath(p,t.expression))!=e.enclosingElement)return null
                    if(e.enclosingElement==keys)return Known(emptyList(),emptyList(),"forge-biome")
                    val q=qualify(t.expression,registryName)?:return null
                    return Known(listOf(t)+q.nodes,q.edits+(renamed(t,field,name)?:return null),name)
                }
                fun resource(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? NewClassTree?:return null
                    val m=executable(p,id)?:return null
                    if(m.kind!=ElementKind.CONSTRUCTOR || t.classBody!=null || t.enclosingExpression!=null || t.typeArguments.isNotEmpty() ||
                        t.arguments.size!=m.parameters.size || m.parameters.any{it.asType().toString()!="java.lang.String"})return null
                    val text=t.arguments.map { a-> (unwrap(TreePath(p,a)).leaf as? LiteralTree)?.value as? String ?:return null }
                    if(text.any { it.length>1024 })return null
                    val ok=when(text.size) {
                        1 -> complete.matches(text[0])
                        2 -> namespace.matches(text[0]) && route.matches(text[1])
                        else -> false
                    }
                    if(!ok)return null
                    val q=qualify(t.identifier,idName)?:return null
                    return q.copy(shape=text.joinToString(":"))
                }
                fun factory(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val call=p.leaf as? MethodInvocationTree?:return null
                    val sel=call.methodSelect as? MemberSelectTree?:return null
                    val m=executable(p,native)?:return null
                    if(!m.simpleName.contentEquals(create) || Modifier.STATIC !in m.modifiers ||
                        m.parameters.size!=2 || !erases(m.parameters[0].asType(),native) ||
                        !erases(m.parameters[1].asType(),id) || !erases(m.returnType,native) ||
                        call.typeArguments.isNotEmpty() || call.arguments.size!=2 ||
                        tr.getElement(TreePath(TreePath(p,sel),sel.expression))!=native)return null
                    val select=qualify(sel.expression,owner)?:return null
                    val k=registry(TreePath(p,call.arguments[0]))?:return null
                    val r=resource(TreePath(p,call.arguments[1]))?:return null
                    return Known(select.nodes+k.nodes+r.nodes,select.edits+k.edits+r.edits+(renamed(sel,create,"create")?:return null),
                        k.shape+":"+r.shape)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    if(c.typeArguments.isNotEmpty())return null
                    val a=TreePath(TreePath(p,t),t.expression)
                    if(t.identifier.contentEquals(parent)) {
                        val m=executable(p,native)?:return null
                        if(Modifier.STATIC in m.modifiers || m.returnType.kind!=TypeKind.BOOLEAN ||
                            c.arguments.size!=1 || m.parameters.size!=1 || !erases(m.parameters[0].asType(),native))return null
                        val left=factory(a)?:return null
                        val right=registry(TreePath(p,c.arguments.single()))?:return null
                        return Known(left.nodes+right.nodes,left.edits+right.edits+(renamed(t,parent,"isFor")?:return null),
                            left.shape+"?"+right.shape)
                    }
                    if(!t.identifier.contentEquals("toString") || c.arguments.isNotEmpty())return null
                    val m=executable(p,id)?:return null
                    if(Modifier.STATIC in m.modifiers || m.returnType.toString()!="java.lang.String" || m.parameters.isNotEmpty())return null
                    val read=a.leaf as? MethodInvocationTree?:return null
                    val selector=read.methodSelect as? MemberSelectTree?:return null
                    val targetRead=when(selector.identifier.toString()) {
                        where -> "location"
                        "getRegistryName" -> "getRegistryName"
                        else -> return null
                    }
                    val getter=executable(a,native)?:return null
                    if(Modifier.STATIC in getter.modifiers || !erases(getter.returnType,id) ||
                        getter.parameters.isNotEmpty() || read.arguments.isNotEmpty() || read.typeArguments.isNotEmpty())return null
                    val key=factory(TreePath(TreePath(a,selector),selector.expression))?:return null
                    return key.copy(edits=key.edits+(renamed(selector,selector.identifier.toString(),targetRead)?:return null),
                        shape=key.shape+"."+targetRead)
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
                        if(!t.isStatic && old && n in fromTo.keys) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && fromTo.keys.any { n.startsWith(it+".") }) {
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
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitBinary(t:BinaryTree,x:Unit) {
                        if(t.kind in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO)) {
                            val left=factory(TreePath(currentPath,t.leftOperand))
                            val right=factory(TreePath(currentPath,t.rightOperand))
                            if(left!=null && right!=null) {
                                (left.nodes+right.nodes).forEach{allowed.add(it)}
                                hits.add(Hit(mark(t),left.shape+":"+t.kind+":"+right.shape,left.edits+right.edits))
                            }
                        }
                        super.visitBinary(t,x)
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
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in fromTo.keys } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production resource-key source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production resource-key source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Resource key cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected resource-key profile and two independently pinned stock SDKs" }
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
                return held("Resource keys require fresh exact stock locations or ZERO, bounded chain depth, primitive steps, exact enum constants and scalar/coordinate-tag observation; nullable or mutable inputs and open calls are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping resource-key source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted resource key did not rebind to the same target native registry role and observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Resource key proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move a proven native ResourceKey factory role, preserving canonical identity and resource observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed resource-key proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-resource-key-v1"
        private const val oldType="net.minecraft.util.RegistryKey"
        private const val targetType="net.minecraft.resources.ResourceKey"
        private val namespace=Regex("[a-z0-9_.-]+")
        private val route=Regex("[a-z0-9/._-]+")
        private val complete=Regex("(?:[a-z0-9_.-]+:)?[a-z0-9/._-]+")
    }
}
