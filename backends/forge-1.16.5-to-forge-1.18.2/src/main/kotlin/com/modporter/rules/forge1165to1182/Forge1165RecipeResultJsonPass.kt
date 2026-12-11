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
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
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

/** Preserve only an authenticated stock recipe JSON result and its immediate scalar observation. */
internal class Forge1165RecipeResultJsonPass(private val marker:Path):Pass {
    override val name="Forge typed closed stock recipe result JSON"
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



    private fun check(sources:List<Snapshot>,sdk:Path,gson:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk,gson))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val recipeName=if(old)"net.minecraft.item.crafting.ShapedRecipe" else "net.minecraft.world.item.crafting.ShapedRecipe"
            val stackName=if(old)"net.minecraft.item.ItemStack" else "net.minecraft.world.item.ItemStack"
            val helperName=if(old)"net.minecraft.util.JSONUtils" else "net.minecraft.util.GsonHelper"
            val recipe=requireNotNull(task.elements.getTypeElement(recipeName))
            val stack=requireNotNull(task.elements.getTypeElement(stackName))
            val helper=requireNotNull(task.elements.getTypeElement(helperName))
            val parser=requireNotNull(task.elements.getTypeElement("com.google.gson.JsonParser"))
            val json=requireNotNull(task.elements.getTypeElement("com.google.gson.JsonElement"))
            val obj=requireNotNull(task.elements.getTypeElement("com.google.gson.JsonObject"))
            val moved=setOf(recipe,helper,stack)
            require((moved+setOf(parser,json,obj)).all{tr.getPath(it)==null})
            val mcp=old && recipe.enclosedElements.any{it.simpleName.contentEquals("deserializeItem")}
            val loader=if(mcp)"deserializeItem" else if(old)"itemFromJson" else "itemStackFromJson"
            val getObject=if(mcp)"getJsonObject" else "getAsJsonObject"
            val fromTo=mapOf(recipeName to "net.minecraft.world.item.crafting.ShapedRecipe",
                helperName to "net.minecraft.util.GsonHelper")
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
                    return m.takeIf{it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs &&
                        it.typeParameters.isEmpty() && tr.getPath(it)==null}
                }
                fun same(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(m,e.asType())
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
                fun literal(p0:TreePath):String? {
                    val p=unwrap(p0)
                    val a=p.leaf as? MethodInvocationTree?:return null
                    val select=a.methodSelect as? MemberSelectTree?:return null
                    val m=executable(p,json)?:return null
                    if(!m.simpleName.contentEquals("getAsJsonObject") || Modifier.STATIC in m.modifiers ||
                        a.arguments.isNotEmpty() || a.typeArguments.isNotEmpty() || m.parameters.isNotEmpty() || !same(m.returnType,obj))return null
                    val inner=unwrap(TreePath(TreePath(p,select),select.expression))
                    val call=inner.leaf as? MethodInvocationTree?:return null
                    val parse=call.methodSelect as? MemberSelectTree?:return null
                    val method=executable(inner,parser)?:return null
                    if(!method.simpleName.contentEquals("parse") || Modifier.STATIC in method.modifiers ||
                        call.arguments.size!=1 || call.typeArguments.isNotEmpty() ||
                        method.parameters.map { it.asType().toString() }!=listOf("java.lang.String") || !same(method.returnType,json))return null
                    val maker=unwrap(TreePath(TreePath(inner,parse),parse.expression))
                    val ctor=maker.leaf as? NewClassTree?:return null
                    val ctorDef=executable(maker,parser)?:return null
                    if(ctorDef.kind!=ElementKind.CONSTRUCTOR || ctor.classBody!=null || ctor.enclosingExpression!=null ||
                        ctor.arguments.isNotEmpty() || ctor.typeArguments.isNotEmpty() || ctorDef.parameters.isNotEmpty())return null
                    return (unwrap(TreePath(inner,call.arguments.single())).leaf as? LiteralTree)?.value as? String
                }
                fun schema(raw:String,outer:Boolean):String? {
                    if(raw.length>512 || raw.any { it.code<32 && it !in "\t\r\n" })return null
                    val body=if(outer) resultEnvelope.matchEntire(raw)?.groupValues?.get(1)?:return null else raw
                    val matched=stockJson.matchEntire(body)?:return null
                    val item=matched.groupValues[1]
                    if(item !in items)return null
                    val count=matched.groupValues[2].ifEmpty{"1"}.toIntOrNull()?.takeIf{it in 1..64}?:return null
                    return "$item:$count:"+if(outer)"result" else "direct"
                }
                fun parsed(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    literal(p)?.let { raw-> return schema(raw,false)?.let { Known(emptyList(),emptyList(),it) } }
                    val c=p.leaf as? MethodInvocationTree?:return null
                    val t=c.methodSelect as? MemberSelectTree?:return null
                    val m=executable(p,helper)?:return null
                    if(!m.simpleName.contentEquals(getObject) || Modifier.STATIC !in m.modifiers ||
                        c.arguments.size!=2 || c.typeArguments.isNotEmpty() || m.parameters.size!=2 ||
                        !same(m.parameters[0].asType(),obj) || m.parameters[1].asType().toString()!="java.lang.String" ||
                        !same(m.returnType,obj) || tr.getElement(TreePath(TreePath(p,t),t.expression))!=helper)return null
                    if((unwrap(TreePath(p,c.arguments[1])).leaf as? LiteralTree)?.value!="result")return null
                    val key=literal(TreePath(p,c.arguments[0]))?.let { schema(it,true) }?:return null
                    val q=qualify(t.expression,helperName)?:return null
                    return Known(q.nodes,q.edits+(renamed(t,getObject,"getAsJsonObject")?:return null),key)
                }
                fun resultStack(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val c=p.leaf as? MethodInvocationTree?:return null
                    val t=c.methodSelect as? MemberSelectTree?:return null
                    val m=executable(p,recipe)?:return null
                    if(!m.simpleName.contentEquals(loader) || Modifier.STATIC !in m.modifiers ||
                        c.arguments.size!=1 || c.typeArguments.isNotEmpty() || m.parameters.size!=1 ||
                        !same(m.parameters[0].asType(),obj) || !same(m.returnType,stack) ||
                        tr.getElement(TreePath(TreePath(p,t),t.expression))!=recipe)return null
                    val arg=parsed(TreePath(p,c.arguments.single()))?:return null
                    val r=qualify(t.expression,recipeName)?:return null
                    return Known(r.nodes+arg.nodes,r.edits+arg.edits+(renamed(t,loader,"itemStackFromJson")?:return null),arg.shape)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    val name=t.identifier.toString()
                    if(name !in setOf("getCount","isEmpty") || c.arguments.isNotEmpty() || c.typeArguments.isNotEmpty())return null
                    val m=executable(p,stack)?:return null
                    if(Modifier.STATIC in m.modifiers || m.parameters.isNotEmpty() ||
                        m.returnType.kind!=(if(name=="getCount")TypeKind.INT else TypeKind.BOOLEAN))return null
                    return resultStack(TreePath(TreePath(p,t),t.expression))?.let{it.copy(shape=it.shape+"."+name)}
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
                        scanned.firstOrNull { it.leaf.toString() in fromTo.keys }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production recipe-result-json source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production recipe-result-json source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Recipe JSON cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==5 && parts[0]==profile) { "Expected sealed recipe profile with two authenticated named SDKs and their pinned Gson libraries" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val oldGson=Path.of(parts[3]);val newGson=Path.of(parts[4])
            val pinOld=gsonProof(oldGson,oldGsonSha);val pinNew=gsonProof(newGson,newGsonSha)
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,oldGson,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Recipe JSONs require fresh exact stock locations or ZERO, bounded chain depth, primitive steps, exact enum constants and scalar/coordinate-tag observation; nullable or mutable inputs and open calls are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping recipe-result-json source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,newGson,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted recipe JSON did not rebind to exact native result parsing and observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk();pinOld();pinNew()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Recipe JSON proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move the native parsing of a sealed recipe item/count without changing its schema or native observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed recipe-result-json proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-recipe-result-json-v1"
        private val items=setOf("minecraft:paper","minecraft:stick","minecraft:iron_sword","minecraft:stone")
        private val stockJson=Regex("""\s*\{\s*"item"\s*:\s*"([a-z:_]+)"\s*(?:,\s*"count"\s*:\s*([1-9][0-9]?)\s*)?}\s*""")
        private val resultEnvelope=Regex("""\s*\{\s*"result"\s*:\s*(\{[^{}]*})\s*}\s*""")
        // Mojang version metadata SHA1: c4ba5371a29ac9b2ad6129b1d39ea38750043eff / 8a432c1d6825781e21a02db2e2c33c5fde2833b9.
        private const val oldGsonSha="c6221763bd79c4f1c3dc7f750b5f29a0bb38b367b81314c4f71896e340c40825"
        private const val newGsonSha="d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e"
        private data class Identity(val key:Any,val length:Long,val mtime:java.nio.file.attribute.FileTime)
        private fun gsonProof(path:Path,expected:String):()->Unit {
            fun stamp():Identity {
                require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
                val s=Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
                return Identity(requireNotNull(s.fileKey()),s.size(),s.lastModifiedTime())
            }
            val before=stamp()
            require(before.length in 1..1_000_000)
            val verify={
                require(stamp()==before){"Recipe Gson dependency changed"}
                val hash=MessageDigest.getInstance("SHA-256")
                Files.newInputStream(path,READ,NOFOLLOW_LINKS).use{
                    val bytes=ByteArray(65_536)
                    var seen=0L
                    while(true) {
                        val n=it.read(bytes)
                        if(n<0)break
                        seen+=n
                        require(seen<=before.length)
                        hash.update(bytes,0,n)
                    }
                    require(seen==before.length)
                }
                require(HexFormat.of().formatHex(hash.digest())==expected && stamp()==before){"Recipe Gson dependency does not match the pinned role"}
                JarFile(path.toFile(),false).use{
                    val m=it.manifest?.mainAttributes
                    require(m?.getValue("Class-Path")==null && m?.getValue("Multi-Release")==null){"Indirect recipe Gson artifacts are not accepted"}
                }
            }
            verify()
            return verify
        }
    }
}
