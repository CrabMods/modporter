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


/** Dedicated client type attribution only; graphics and live resize are separate gates. */
internal class Forge1165ClientWindowPass(private val marker:Path):Pass {
    override val name="Forge typed client GUI window local"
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
    private data class Hit(val match:RuleExecution.Match,val owner:String?,val edits:List<Edit>)
    private data class Row(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private data class Result(val rows:Map<Path,Row>,val valid:Boolean)
    private fun inspect(sources:List<Snapshot>,cp:List<Path>,old:Boolean,ex:RuleExecution):Result {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diag=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diag,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp)
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diag,listOf("-proc:none","--release",if(old)"8" else "17"),
                null,sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            fun native(name:String):TypeElement {
                val t=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(t)==null) { "Authored source shadows stock client ABI" }
                return t
            }
            val windowName=if(old)oldWindow else targetWindow
            val window=native(windowName)
            val client=native("net.minecraft.client.Minecraft")
            val annotation=native("net.minecraftforge.api.distmarker.OnlyIn")
            val dist=native("net.minecraftforge.api.distmarker.Dist")
            require(Modifier.FINAL in window.modifiers)
            fun stockReceiver(m:ExecutableElement?,owner:TypeElement,n:String,result:TypeElement?,static:Boolean):Boolean =
                m?.enclosingElement==owner && m.simpleName.contentEquals(n) && m.parameters.isEmpty() &&
                    Modifier.PUBLIC in m.modifiers && (Modifier.STATIC in m.modifiers)==static &&
                    if(result!=null) task.types.isSameType(m.returnType,result.asType()) else m.returnType.kind==TypeKind.INT
            fun nativeAnnotation(e:javax.lang.model.element.Element):Boolean = e.annotationMirrors.any { a ->
                a.annotationType.asElement()==annotation && a.elementValues.entries.any { (k,v) ->
                    val value=v.value as? VariableElement
                    k.simpleName.contentEquals("value") && value?.enclosingElement==dist && value.simpleName.contentEquals("CLIENT")
                }
            }
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if (a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun init(p:TreePath):Boolean {
                    val i=p.leaf as? MethodInvocationTree ?:return false
                    val sel=i.methodSelect as? MemberSelectTree ?:return false
                    val sp=TreePath(p,sel)
                    if(i.arguments.isNotEmpty() || i.typeArguments.isNotEmpty() ||
                        !stockReceiver(tr.getElement(sp) as? ExecutableElement,client,"getWindow",window,false))return false
                    val r=sel.expression as? MethodInvocationTree ?:return false
                    val ms=r.methodSelect as? MemberSelectTree ?:return false
                    val rp=TreePath(sp,r);val mp=TreePath(rp,ms)
                    return r.arguments.isEmpty() && r.typeArguments.isEmpty() && tr.getElement(TreePath(mp,ms.expression))==client &&
                        stockReceiver(tr.getElement(mp) as? ExecutableElement,client,"getInstance",client,true)
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>()
                data class Local(val declaration:VariableTree,val edit:Edit?,val reads:MutableList<String> = mutableListOf())
                val locals=linkedMapOf<VariableElement,Local>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val readReceivers=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="com" || it.startsWith("com.mojang") }==true
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="com")blocked=true
                        if(q==windowName || q.startsWith(windowName+".")) {
                            val r=span(t)
                            if(!old || t.isStatic || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(windowName)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("com"))blocked=true
                        val e=tr.getElement(currentPath) as? TypeElement
                        if(e!=null && task.types.isSubtype(e.asType(),client.asType()))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("com"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("com"))blocked=true
                        val e=tr.getElement(currentPath) as? VariableElement
                        if(e!=null && task.types.isSameType(e.asType(),window.asType())) {
                            val enclosing=e.enclosingElement
                            val cls=enclosing.enclosingElement as? TypeElement
                            val r=span(t.type)
                            val raw=r?.let { f.text.substring(it) }
                            val bindingAllowed=if(old)setOf(windowName,"MainWindow")else setOf(windowName)
                            if(e.kind==ElementKind.LOCAL_VARIABLE && r!=null && raw in bindingAllowed &&
                                (nativeAnnotation(enclosing) || cls?.let(::nativeAnnotation)==true) &&
                                t.initializer?.let { init(TreePath(currentPath,it)) }==true) {
                                allowed.add(t.type)
                                locals[e]=Local(t,if(old) Edit(r.first,r.last+1,targetWindow) else null)
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val select=t.methodSelect as? MemberSelectTree
                        val receiver=select?.expression as? IdentifierTree
                        if(select!=null && receiver!=null) {
                            val sp=TreePath(currentPath,select)
                            val e=tr.getElement(TreePath(sp,receiver)) as? VariableElement
                            val n=select.identifier.toString()
                            if(e!=null && e in locals && n in dimensions && t.arguments.isEmpty() && t.typeArguments.isEmpty() &&
                                stockReceiver(tr.getElement(sp) as? ExecutableElement,window,n,null,false)) {
                                locals.getValue(e).reads.add(n)
                                readReceivers.add(receiver)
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
                for((e,local) in locals) {
                    val owner=if(local.reads.isNotEmpty())e.simpleName.toString()+":"+local.reads.joinToString(",")else null
                    hits.add(Hit(mark(local.declaration),owner,listOfNotNull(local.edit)))
                }
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==window && p.leaf !in allowed) ||
                        (e is VariableElement && e in locals && p.leaf !in readReceivers)) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                result[f.file]=Row(hits,imports,blocked)
            }
            return Result(result,diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR })
        }
    }
    private fun verifyDependency(f:Path,expected:String) {
        require(f.isAbsolute && f.toRealPath()==f && Files.isRegularFile(f,NOFOLLOW_LINKS))
        val attrs=Files.readAttributes(f,java.nio.file.attribute.BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(attrs.size() in 1L..2_000_000L)
        val hash=java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(f,NOFOLLOW_LINKS).use { stream ->
            val buf=ByteArray(16_384)
            while(true) {
                val n=stream.read(buf)
                if(n<0)break
                hash.update(buf,0,n)
            }
        }
        require(java.util.HexFormat.of().formatHex(hash.digest())==expected) { "Client compile dependency is not independently pinned" }
        val after=Files.readAttributes(f,java.nio.file.attribute.BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(after.fileKey()!=null && after.fileKey()==attrs.fileKey() && after.lastModifiedTime()==attrs.lastModifiedTime() && after.size()==attrs.size())
        java.util.jar.JarFile(f.toFile(),false).use { j ->
            val m=j.manifest?.mainAttributes
            require(m?.getValue("Class-Path")==null) { "Indirect client dependency classpath is not accepted" }
            val versions=j.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("META-INF/versions/") }
                .map { it.name }.toSet()
            val expectedVersions=when(expected) {
                depPins[2] -> setOf("META-INF/versions/9/module-info.class",
                    "META-INF/versions/9/org/lwjgl/system/CheckIntrinsics.class",
                    "META-INF/versions/9/org/lwjgl/system/MultiReleaseTextDecoding.class",
                    "META-INF/versions/9/org/lwjgl/system/StackWalkUtil.class",
                    "META-INF/versions/10/org/lwjgl/system/MathUtil.class",
                    "META-INF/versions/10/org/lwjgl/system/MultiReleaseMemCopy.class")
                depPins[3] -> setOf("META-INF/versions/9/module-info.class")
                else -> emptySet()
            }
            require(versions==expectedVersions &&
                (m?.getValue("Multi-Release")?.equals("true",ignoreCase=true)==true)==expectedVersions.isNotEmpty()) {
                "Unexpected versioned compile-only client dependency layout"
            }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production client-window source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production client-window source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Client-window cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==7 && pieces[0]==profile) { "Expected client window profile and two pinned Forge SDKs" }
        val old=Path.of(pieces[1]);val target=Path.of(pieces[2])
        val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,target)
        val nativeDeps=pieces.drop(3).map(Path::of)
        val verifyContext = {
            verifySdk()
            nativeDeps.zip(depPins).forEach { (f,pin) -> verifyDependency(f,pin) }
        }
        verifyContext()
        val oldCp=listOf(old,nativeDeps[0],nativeDeps[2],nativeDeps[3])
        val targetCp=listOf(target,nativeDeps[1],nativeDeps[2],nativeDeps[3])
        val root=projectDir.toAbsolutePath().normalize()
        val input=cohort(root)
        if(input.isEmpty()) PassResult(name,emptyList())
        else {
            val ex=RuleExecution()
            val a=inspect(input,oldCp,true,ex)
            val hits=a.rows.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.match.refuse(reason) }
                return ex.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty()) PassResult(name,emptyList())
            else if(!a.valid || a.rows.values.any { it.blocked } || hits.any { it.owner==null })
                held("Client Window requires @OnlyIn(CLIENT), direct native singleton initialization and closed local reads of GUI-scaled width or height")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping client-window edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,targetCp,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted client Window did not rebind the same native access chain and exact local reads")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifyContext()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "Client-window proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind local client Window for native GUI-scaled width or height reads",
                            it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"Client window proof failed"))
    }

    companion object {
        const val profile="forge-native-java-gui-window-read-v1"
        private const val oldWindow="net.minecraft.client.MainWindow"
        private const val targetWindow="com.mojang.blaze3d.platform.Window"
        private val dimensions=setOf("getGuiScaledWidth","getGuiScaledHeight")
        private val depPins=listOf(
            "46d9d0b4a42ab220a2baa25807bc7a076c2cb51594fa6c013c595f43b92956b3",
            "a98901a786a5cf7bba1645aeca51f4ae6cc05525332178baeba72babcd76e499",
            "8b68a824a3ab18f26b808ebaf12abbdf493914fcb5547c100cea41e4664f92c2",
            "1da32be6a4125aec3e20bef9a46fbb776431889657d58c1fe21fc4bfdd81e06a",
        )
    }
}
