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


/** Rebind the 14 native tag-kind constants; preserve Java's compile-time int expression type. */
internal class Forge1165NbtDiscriminatorPass(private val marker:Path):Pass {
    override val name="Forge typed NBT discriminator constants"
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
            fun native(name:String):TypeElement {
                val t=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(t)==null) { "Authored source shadows stock NBT constants" }
                return t
            }
            val owner=native(if(old)sourceOwner else targetOwner)
            val container=if(old)native(sourceContainer)else null
            val kind=if(old)TypeKind.INT else TypeKind.BYTE
            val fields=owner.enclosedElements.filterIsInstance<VariableElement>().associateBy { it.simpleName.toString() }
            require(constants.all { (n,v) -> fields[n]?.let { f ->
                f.kind==ElementKind.FIELD && f.asType().kind==kind &&
                    f.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) &&
                    (f.constantValue as? Number)?.toInt()==v
            }==true }) { "Stock NBT tag kind catalogue is incompatible" }
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if (a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>();val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun cover(t:Tree) {
                    covered.add(t)
                    if(t is MemberSelectTree) cover(t.expression)
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(old && (q==sourceContainer || q.startsWith(sourceContainer+"."))) {
                            val r=span(t)
                            if(t.isStatic || q !in setOf(sourceContainer,sourceOwner) || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(q)+"[ \t]*;"))) {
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
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        val p=currentPath
                        scanned.add(p)
                        val n=t.identifier.toString()
                        val e=tr.getElement(p) as? VariableElement
                        if(e!=null && e.enclosingElement==owner && n in constants) {
                            val r=span(t)
                            val qualifier=span(t.expression)?.let { f.text.substring(it) }
                            val cast=p.parentPath?.leaf as? TypeCastTree
                            val stable=if(old) qualifier in setOf(sourceOwner,"Constants.NBT","NBT")
                                else qualifier==targetOwner && cast?.expression===t &&
                                    tr.getTypeMirror(p.parentPath)?.kind==TypeKind.INT &&
                                    span(cast.type)?.let { f.text.substring(it) }=="int"
                            if(r!=null && e==fields[n] && tr.getElement(TreePath(p,t.expression))==owner &&
                                stable && f.text.substring(r)=="$qualifier.$n") {
                                cover(t)
                                hits.add(Hit(mark(t),"$n=${constants[n]}",if(old)
                                    listOf(Edit(r.first,r.last+1,"((int) $targetOwner.$n)")) else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==owner || container!=null && e==container || e is VariableElement && e.enclosingElement==owner) &&
                        p.leaf !in covered) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production NBT-discriminator source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production NBT-discriminator source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "NBT-discriminator cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected NBT discriminator profile and two pinned Forge SDKs" }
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
                held("NBT discriminator requires an exact Forge compile-time int constant and a non-evaluated native qualifier")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping NBT-discriminator edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted NBT discriminator did not rebind to the same int constant value and exact target native byte field")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "NBT-discriminator proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Preserve Forge NBT discriminator constant value and int expression type",
                            it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"NBT discriminator proof failed"))
    }

    companion object {
        const val profile="forge-native-java-nbt-discriminator-int-v1"
        private const val sourceContainer="net.minecraftforge.common.util.Constants"
        private const val sourceOwner="$sourceContainer.NBT"
        private const val targetOwner="net.minecraft.nbt.Tag"
        private val constants=listOf("END","BYTE","SHORT","INT","LONG","FLOAT","DOUBLE","BYTE_ARRAY",
            "STRING","LIST","COMPOUND","INT_ARRAY","LONG_ARRAY","ANY_NUMERIC").mapIndexed { i,s ->
                "TAG_$s" to if(i==13)99 else i
            }.toMap()
    }
}
