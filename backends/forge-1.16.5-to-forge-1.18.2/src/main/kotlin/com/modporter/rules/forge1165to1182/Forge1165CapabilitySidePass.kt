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


/** Rebind a complete, side-independent native ICapabilityProvider override; never migrate capability storage. */
internal class Forge1165CapabilitySidePass(private val marker:Path):Pass {
    override val name="Forge typed side-independent capability provider"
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
                require(tr.getPath(t)==null) { "Authored source shadows stock capability ABI" }
                return t
            }
            val sideName=if(old)oldDirection else targetDirection
            val side=native(sideName)
            val provider=native(providerName)
            val capability=native(capabilityName)
            val optional=native(optionalName)
            fun same(t:javax.lang.model.type.TypeMirror,el:TypeElement)=task.types.isSameType(task.types.erasure(t),task.types.erasure(el.asType()))
            fun typed(t:javax.lang.model.type.TypeMirror,raw:TypeElement,v:javax.lang.model.type.TypeMirror):Boolean {
                val d=t as? javax.lang.model.type.DeclaredType ?:return false
                return same(t,raw) && d.typeArguments.singleOrNull()?.let { task.types.isSameType(it,v) }==true
            }
            fun exact(m:ExecutableElement):Boolean {
                val v=m.typeParameters.singleOrNull()?.asType() ?:return false
                return m.simpleName.contentEquals("getCapability") && m.parameters.size==2 &&
                    typed(m.parameters[0].asType(),capability,v) && same(m.parameters[1].asType(),side) &&
                    typed(m.returnType,optional,v)
            }
            val contract=provider.enclosedElements.filterIsInstance<ExecutableElement>().single { exact(it) }
            require(Modifier.ABSTRACT in contract.modifiers && Modifier.PUBLIC in contract.modifiers)
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if (a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(q==sideName || q.startsWith(sideName+".")) {
                            val r=span(t)
                            if(!old || t.isStatic || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(sideName)+"[ \t]*;"))) blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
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
                    override fun visitMethod(t:MethodTree,x:Unit) {
                        val m=tr.getElement(currentPath) as? ExecutableElement
                        val owner=m?.enclosingElement as? TypeElement
                        if(m!=null && owner!=null && t.name.contentEquals("getCapability") &&
                            owner.interfaces.any { same(it,provider) } && task.elements.overrides(m,contract,owner)) {
                            val param=t.parameters.getOrNull(1)
                            val type=param?.type
                            val r=type?.let(::span)
                            val paramElement=m.parameters.getOrNull(1)
                            val body=t.body
                            var read=false
                            if(body!=null) object:TreePathScanner<Unit,Unit>() {
                                override fun visitIdentifier(id:IdentifierTree,x:Unit) {
                                    if(tr.getElement(currentPath)==paramElement)read=true
                                    super.visitIdentifier(id,x)
                                }
                            }.scan(TreePath(currentPath,body),Unit)
                            val raw=r?.let { f.text.substring(it) }
                            val expectedRaw = if(old) setOf(sideName,"Direction") else setOf(sideName)
                            val owns = !read && body!=null && r!=null && raw in expectedRaw && paramElement!=null &&
                                exact(m) && Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
                                owner.qualifiedName.isNotEmpty() &&
                                owner.enclosedElements.filterIsInstance<ExecutableElement>().count { it.simpleName.contentEquals("getCapability") }==1
                            if(owns && type!=null && r!=null) {
                                allowed.add(type)
                                hits.add(Hit(mark(t),owner.qualifiedName.toString(),if(old)listOf(Edit(r.first,r.last+1,targetDirection))else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitMethod(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberReference(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==side || e is VariableElement && e.enclosingElement==side) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                    // Co-ownership is bounded to declarations. Other calls or member references using the
                    // source capability operation can depend on overload/receiver behavior; do not edit them.
                    if(e is ExecutableElement && e.simpleName.contentEquals("getCapability")) {
                        val decl=e.enclosingElement as? TypeElement
                        if(decl==provider || (decl!=null && task.elements.overrides(e,contract,decl))) {
                            blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                        }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production capability-side source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production capability-side source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Capability-side cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected capability side profile and two pinned Forge SDKs" }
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
                held("Capability-side rewrite requires the complete native override, an unused side parameter and no unmigrated Direction or capability caller")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping capability-side edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted capability side did not rebind the same complete native override")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "Capability-side proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind unused direction parameter of a native Forge capability provider override",
                            it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"Capability side proof failed"))
    }

    companion object {
        const val profile="forge-native-java-capability-unused-side-v1"
        private const val providerName="net.minecraftforge.common.capabilities.ICapabilityProvider"
        private const val capabilityName="net.minecraftforge.common.capabilities.Capability"
        private const val optionalName="net.minecraftforge.common.util.LazyOptional"
        private const val oldDirection="net.minecraft.util.Direction"
        private const val targetDirection="net.minecraft.core.Direction"
    }
}
