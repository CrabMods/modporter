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
import javax.lang.model.type.ArrayType
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Preserve ordered native style application to owned text components without asserting locale equivalence. */
internal class Forge1165OwnedComponentStylePass(private val marker:Path):Pass {
    override val name="Forge typed owned component formatting"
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



    private fun check(sources:List<Snapshot>,sdk:Path,libs:List<Path>,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk)+libs)
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val house=if(old)"net.minecraft.util.text." else "net.minecraft.network.chat."
            val compName=house+if(old)"ITextComponent" else "Component"
            val mutableName=house+if(old)"IFormattableTextComponent" else "MutableComponent"
            val litName=house+if(old)"StringTextComponent" else "TextComponent"
            val trName=house+if(old)"TranslationTextComponent" else "TranslatableComponent"
            val formatName=if(old)house+"TextFormatting" else "net.minecraft.ChatFormatting"
            val comp=requireNotNull(task.elements.getTypeElement(compName))
            val mutable=requireNotNull(task.elements.getTypeElement(mutableName))
            val lit=requireNotNull(task.elements.getTypeElement(litName))
            val translation=requireNotNull(task.elements.getTypeElement(trName))
            val format=requireNotNull(task.elements.getTypeElement(formatName))
            val style=requireNotNull(task.elements.getTypeElement(house+"Style"))
            val serializer=requireNotNull(task.elements.getTypeElement(compName+".Serializer"))
            val moved=setOf(comp,mutable,lit,translation,format,style,serializer)
            require(moved.all { tr.getPath(it)==null })
            val legacy=old && mutable.enclosedElements.any{it.simpleName.contentEquals("mergeStyle")}
            val decorate=if(legacy)"mergeStyle" else "withStyle"
            val compat=mapOf(compName to "net.minecraft.network.chat.Component",mutableName to "net.minecraft.network.chat.MutableComponent",
                litName to "net.minecraft.network.chat.TextComponent",trName to "net.minecraft.network.chat.TranslatableComponent",
                formatName to "net.minecraft.ChatFormatting",(compName+".Serializer") to "net.minecraft.network.chat.Component.Serializer")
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
                data class Known(val nodes:List<Tree>,val edits:List<Edit>,val shape:String,val formatted:Int=0)
                fun qualify(tree:Tree, from:String):Known? {
                    val r=span(tree)?:return null
                    val spellings=if(from==compName+".Serializer")setOf(from,compName.substringAfterLast('.')+".Serializer","Serializer")
                    else setOf(from,from.substringAfterLast('.'))
                    if(f.text.substring(r) !in spellings)return null
                    val nodes=if(from==compName+".Serializer" && tree is MemberSelectTree) listOf(tree,tree.expression) else listOf(tree)
                    return Known(nodes,if(old)listOf(Edit(r.first,r.last+1,compat.getValue(from)))else emptyList(),"")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement?:return null
                    return m.takeIf{it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && tr.getPath(it)==null &&
                        it.typeParameters.isEmpty()}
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
                fun content(p:TreePath):Any?=(unwrap(p).leaf as? LiteralTree)?.value
                fun formatConstant(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree?:return null
                    val e=tr.getElement(p) as? VariableElement?:return null
                    val name=e.simpleName.toString()
                    if(e.enclosingElement!=format || e.kind!=ElementKind.ENUM_CONSTANT ||
                        !same(e.asType(),format) || name !in formats ||
                        tr.getElement(TreePath(p,t.expression))!=format)return null
                    val q=qualify(t.expression,formatName)?:return null
                    return Known(q.nodes+listOf(t),q.edits,name)
                }
                fun component(p0:TreePath,depth:Int):Known? {
                    if(depth>10)return null
                    val p=unwrap(p0)
                    val leaf=p.leaf
                    if(leaf is NewClassTree) {
                        val type=(tr.getElement(p) as? ExecutableElement)?.enclosingElement as? TypeElement ?:return null
                        if(type !in setOf(lit,translation))return null
                        val m=executable(p,type)?:return null
                        if(m.kind!=ElementKind.CONSTRUCTOR || leaf.classBody!=null || leaf.enclosingExpression!=null ||
                            leaf.typeArguments.isNotEmpty() || m.parameters.firstOrNull()?.asType()?.toString()!="java.lang.String" ||
                            leaf.arguments.isEmpty())return null
                        val text=content(TreePath(p,leaf.arguments[0])) as? String?:return null
                        if(text.length>1024)return null
                        val a=leaf.arguments.drop(1).map { content(TreePath(p,it)) }
                        if(type==lit) {
                            if(m.isVarArgs || m.parameters.size!=1 || a.isNotEmpty())return null
                        } else {
                            if(a.size>1 || a.any{it !is String && it !is Int})return null
                            if(m.parameters.size==1 && (m.isVarArgs || a.isNotEmpty()))return null
                            if(m.parameters.size!=1 && (m.parameters.size!=2 || !m.isVarArgs ||
                                (m.parameters[1].asType() as? ArrayType)?.componentType?.toString()!="java.lang.Object"))return null
                        }
                        val q=qualify(leaf.identifier,type.qualifiedName.toString())?:return null
                        return q.copy(shape=(if(type==lit)"literal" else "translate")+":"+(a.singleOrNull()?.javaClass?.name?:"none"))
                    }
                    val t=leaf as? MethodInvocationTree?:return null
                    val select=t.methodSelect as? MemberSelectTree?:return null
                    val m=executable(p,mutable)?:return null
                    if(Modifier.STATIC in m.modifiers || t.typeArguments.isNotEmpty() || !same(m.returnType,mutable))return null
                    val recv=component(TreePath(TreePath(p,select),select.expression),depth+1)?:return null
                    val name=m.simpleName.toString()
                    if(name==decorate) {
                        val n=t.arguments.size
                        if(m.parameters.size!=1 || recv.formatted+n>2 || n !in 1..2)return null
                        val typ=m.parameters.single().asType()
                        if(m.isVarArgs) {
                            val arg=(typ as? ArrayType)?.componentType?:return null
                            if(!same(arg,format) || n!=2)return null
                        } else if(n!=1 || !same(typ,format))return null
                        val peer=t.arguments.map { formatConstant(TreePath(p,it)) ?:return null }
                        return Known(recv.nodes+peer.flatMap{it.nodes},recv.edits+peer.flatMap{it.edits}+
                            (renamed(select,decorate,"withStyle")?:return null),
                            recv.shape+"|style"+n+":"+peer.joinToString(",",transform=Known::shape),recv.formatted+n)
                    }
                    if(name!=(if(legacy)"appendSibling" else "append") || m.isVarArgs || m.parameters.size!=1 ||
                        t.arguments.size!=1 || !same(m.parameters[0].asType(),comp))return null
                    val child=component(TreePath(p,t.arguments.single()),depth+1)?:return null
                    return Known(recv.nodes+child.nodes,recv.edits+child.edits+(renamed(select,name,"append")?:return null),
                        recv.shape+"|append("+child.shape+")",recv.formatted)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    if(c.typeArguments.isNotEmpty())return null
                    val n=t.identifier.toString()
                    if(n=="toJson") {
                        if(c.arguments.size!=1)return null
                        val m=executable(p,serializer)?:return null
                        if(Modifier.STATIC !in m.modifiers || m.returnType.toString()!="java.lang.String" ||
                            m.parameters.size!=1 || !same(m.parameters.single().asType(),comp) ||
                            tr.getElement(TreePath(TreePath(p,t),t.expression))!=serializer)return null
                        val q=qualify(t.expression,compName+".Serializer")?:return null
                        val k=component(TreePath(p,c.arguments.single()),0)?:return null
                        if("style" !in k.shape)return null
                        return Known(q.nodes+k.nodes,q.edits+k.edits,k.shape+"|json")
                    }
                    val key=n.removePrefix(if(legacy)"get" else "is")
                    if(key !in booleans || n==(key) || c.arguments.isNotEmpty())return null
                    val m=executable(p,style)?:return null
                    if(Modifier.STATIC in m.modifiers || m.returnType.kind!=TypeKind.BOOLEAN || m.parameters.isNotEmpty())return null
                    val from=unwrap(TreePath(TreePath(p,t),t.expression))
                    val view=from.leaf as? MethodInvocationTree?:return null
                    val look=view.methodSelect as? MemberSelectTree?:return null
                    val getter=executable(from,comp)?:return null
                    if(!getter.simpleName.contentEquals("getStyle") || Modifier.STATIC in getter.modifiers ||
                        !same(getter.returnType,style) || getter.parameters.isNotEmpty() ||
                        view.arguments.isNotEmpty() || view.typeArguments.isNotEmpty())return null
                    val chain=component(TreePath(TreePath(from,look),look.expression),0)?:return null
                    if("style" !in chain.shape)return null
                    return chain.copy(edits=chain.edits+(renamed(t,n,"is"+key)?:return null),shape=chain.shape+"|view:"+key)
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
                        if(!t.isStatic && old && n in compat.keys) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && compat.keys.any { n.startsWith(it+".") }) {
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
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in compat.keys } ?:
                        scanned.firstOrNull { it.leaf.toString() in compat.keys }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned-component-style source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned-component-style source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Component style cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==7 && parts[0]==profile) { "Expected owned component style profile, stock SDK roles, then pinned Brigadier and Gson roles" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val oldBrig=Path.of(parts[3]);val newBrig=Path.of(parts[4])
            val oldGson=Path.of(parts[5]);val newGson=Path.of(parts[6])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeComponentInputs(old,new,oldBrig,newBrig)
            val pinOld=gsonProof(oldGson,oldGsonSha);val pinNew=gsonProof(newGson,newGsonSha)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,listOf(oldBrig,oldGson),true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Component style requires owned literal or translated components, exact formatting constants, and immediate scalar/serialized observations; locale rendering, mutable aliases and callbacks are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping owned-component-style source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,listOf(newBrig,newGson),false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted component style did not rebind to exact native style overload, append and observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk();pinOld();pinNew()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Component style proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move a closed component style trace without conflating sequential and varargs formatting or localizing text",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned-component-style proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-owned-component-style-v1"
        private val booleans=setOf("Bold","Italic","Underlined","Strikethrough","Obfuscated")
        private val formats=setOf("BLACK","DARK_BLUE","DARK_GREEN","DARK_AQUA","DARK_RED","DARK_PURPLE","GOLD","GRAY",
            "DARK_GRAY","BLUE","GREEN","AQUA","RED","LIGHT_PURPLE","YELLOW","WHITE","OBFUSCATED","BOLD",
            "STRIKETHROUGH","UNDERLINE","ITALIC","RESET")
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
                require(stamp()==before){"Component Gson dependency changed"}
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
                require(HexFormat.of().formatHex(hash.digest())==expected && stamp()==before){"Component Gson dependency does not match the pinned role"}
                JarFile(path.toFile(),false).use{
                    val m=it.manifest?.mainAttributes
                    require(m?.getValue("Class-Path")==null && m?.getValue("Multi-Release")==null){"Indirect component Gson artifacts are not accepted"}
                }
            }
            verify()
            return verify
        }
    }
}
