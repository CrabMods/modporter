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


/** Rebind a native round trip with a fresh four-int tag; never assume the type of borrowed input. */
internal class Forge1165DirectUuidTagPass(private val marker:Path):Pass {
    override val name="Forge typed native direct UUID tag"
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
    private fun inspect(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Result {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diag=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diag,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diag,listOf("-proc:none","--release",if(old)"8" else "17"),
                null,sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            fun stock(name:String):TypeElement {
                val t=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(t)==null) { "Authored source shadows stock UUID tag ABI" }
                return t
            }
            val ownerName=if(old)oldOwner else targetOwner
            val util=stock(ownerName)
            val tag=stock(if(old)"net.minecraft.nbt.INBT" else "net.minecraft.nbt.Tag")
            val intArray=stock(if(old)"net.minecraft.nbt.IntArrayNBT" else "net.minecraft.nbt.IntArrayTag")
            val uuid=stock("java.util.UUID")
            fun exact(e:ExecutableElement?,n:String,arg:TypeElement,r:TypeElement):Boolean =
                e?.enclosingElement==util && e.kind==ElementKind.METHOD && e.simpleName.contentEquals(n) &&
                    e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) && !e.isVarArgs &&
                    e.typeParameters.isEmpty() &&
                    e.parameters.singleOrNull()?.let { task.types.isSameType(it.asType(),arg.asType()) }==true &&
                    task.types.isSameType(e.returnType,r.asType())
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if (a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(x:TreePath):TreePath {
                    var p=x
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun freshUuid(x:TreePath):Boolean {
                    val p=unwrap(x)
                    val c=p.leaf as? NewClassTree ?:return false
                    val e=tr.getElement(p) as? ExecutableElement ?:return false
                    return e.enclosingElement==uuid && e.kind==ElementKind.CONSTRUCTOR &&
                        Modifier.PUBLIC in e.modifiers && e.parameters.map { it.asType().kind }==listOf(TypeKind.LONG,TypeKind.LONG) &&
                        c.typeArguments.isEmpty() && c.arguments.size==2 && c.enclosingExpression==null && c.classBody==null &&
                        c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind in integral }
                }
                fun knownUuid(x:TreePath):Boolean {
                    if(freshUuid(x))return true
                    val p=unwrap(x)
                    val leaf=p.leaf as? IdentifierTree ?:return false
                    val v=tr.getElement(p) as? VariableElement ?:return false
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in v.modifiers ||
                        !task.types.isSameType(v.asType(),uuid.asType()))return false
                    val d=tr.getPath(v) ?:return false
                    val i=(d.leaf as? VariableTree)?.initializer ?:return false
                    return leaf.name.contentEquals(v.simpleName) && freshUuid(TreePath(d,i))
                }
                data class Call(val qualifier:Tree,val edit:Edit,val argument:TreePath)
                fun call(x:TreePath,n:String,arg:TypeElement,r:TypeElement):Call? {
                    val p=unwrap(x)
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val sel=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,sel)
                    val raw=span(sel.expression) ?:return null
                    if(t.arguments.size!=1 || t.typeArguments.isNotEmpty() ||
                        !exact(tr.getElement(sp) as? ExecutableElement,n,arg,r) ||
                        tr.getElement(TreePath(sp,sel.expression))!=util ||
                        f.text.substring(raw) !in (if(old)setOf(ownerName,"NBTUtil")else setOf(ownerName)))return null
                    return Call(sel.expression,Edit(raw.first,raw.last+1,targetOwner),TreePath(p,t.arguments.single()))
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(old && (q==ownerName || q.startsWith(ownerName+"."))) {
                            val r=span(t)
                            if(t.isStatic || q!=ownerName || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(ownerName)+"[ \t]*;"))) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val read=call(p,"loadUUID",tag,uuid)
                        val write=read?.let { call(it.argument,"createUUID",uuid,intArray) }
                        if(read!=null && write!=null && knownUuid(write.argument)) {
                            covered.add(read.qualifier);covered.add(write.qualifier)
                            covered.add(t.methodSelect);covered.add((unwrap(read.argument).leaf as MethodInvocationTree).methodSelect)
                            hits.add(Hit(mark(t),"owned-direct-uuid",if(old)listOf(read.edit,write.edit)else emptyList()))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberReference(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==util || e is ExecutableElement && e.enclosingElement==util) && p.leaf !in covered) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                result[f.file]=Row(hits,imports,blocked)
            }
            return Result(result,diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR })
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
                require(!Files.isSymbolicLink(f)) { "Redirected production direct UUID tag source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production direct UUID tag source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "direct UUID tag cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected direct UUID tag profile and two pinned Forge SDKs" }
        val old=Path.of(pieces[1]);val target=Path.of(pieces[2])
        val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,target)
        val root=projectDir.toAbsolutePath().normalize()
        val input=cohort(root)
        if(input.isEmpty()) PassResult(name,emptyList())
        else {
            val ex=RuleExecution()
            val a=inspect(input,old,true,ex)
            val hits=a.rows.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.match.refuse(reason) }
                return ex.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty()) PassResult(name,emptyList())
            else if(!a.valid || a.rows.values.any { it.blocked } || hits.any { it.owner==null })
                held("Direct UUID tag requires the complete native encoder/decoder pair and nonnull owned UUID; borrowed, malformed or exposed tags remain untouched")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping direct UUID tag edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted direct UUID tag did not rebind to the same native typed encoder/decoder pair")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "direct UUID tag proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind native owned UUID tag encoder and decoder without changing payload or evaluation", it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"direct UUID tag proof failed"))
    }

    companion object {
        const val profile="forge-native-java-direct-owned-uuid-tag-v1"
        private const val oldOwner="net.minecraft.nbt.NBTUtil"
        private const val targetOwner="net.minecraft.nbt.NbtUtils"
        private val integral=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
    }
}
