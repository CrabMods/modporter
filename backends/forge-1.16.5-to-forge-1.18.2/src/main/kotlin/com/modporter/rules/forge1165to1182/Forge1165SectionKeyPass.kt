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
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Remap the primitive packed section-key grammar; never construct a BlockPos or cross coordinate units. */
internal class Forge1165SectionKeyPass(private val marker:Path):Pass {
    override val name="Forge typed primitive section key"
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
    private data class Hit(val outcome:RuleExecution.Match,val signature:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private data class Spec(val target:String,val args:List<TypeKind>,val ret:TypeKind)
    private fun binary(m:ExecutableElement?,tr:Trees,owner:String,static:Boolean):Boolean {
        val t=m?.enclosingElement as? TypeElement ?:return false
        return t.qualifiedName.contentEquals(owner) && tr.getPath(t)==null && tr.getPath(m)==null &&
            Modifier.PUBLIC in m.modifiers && (Modifier.STATIC in m.modifiers)==static &&
            !m.isVarArgs && m.typeParameters.isEmpty()
    }
    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Section-key attribution requires a full JDK" }
        val d=DiagnosticCollector<JavaFileObject>()
        c.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=c.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val spellings=setOf("SectionPos",owner)
            val chunk=if(old)"net.minecraft.util.math.ChunkPos" else "net.minecraft.world.level.ChunkPos"
            val chunkDest="net.minecraft.world.level.ChunkPos"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val approvedQualifiers=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun hit(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun ownerType(e: javax.lang.model.element.Element?,name:String=owner):Boolean =
                    e is TypeElement && e.qualifiedName.contentEquals(name) && tr.getPath(e)==null
                fun hold(t:Tree)=hits.add(Hit(hit(t),null,emptyList()))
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
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(v in setOf(owner,chunk) && old && !t.isStatic) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(v)+"[ \\t]*;"))) blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && (v.startsWith(owner+".") || v.startsWith(chunk+"."))) {
                            hold(t)
                        }
                        // Skip lexical import types; no approved import remains in the projected Java.
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        val m=tr.getElement(currentPath) as? ExecutableElement
                        if(ownerType(m?.enclosingElement)) hold(t)
                        super.visitMemberReference(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val path=currentPath
                        val m=tr.getElement(path) as? ExecutableElement
                        val s=t.methodSelect as? MemberSelectTree
                        val n=s?.identifier?.toString() ?: (t.methodSelect as? IdentifierTree)?.name?.toString()
                        val known=ownerType(m?.enclosingElement)
                        val lexical=s?.expression?.toString()
                        val eligible=n in routeNames && (known || lexical==owner || (m==null && lexical=="SectionPos" && imports.isNotEmpty()))
                        val delegatedTerminal=known && n=="asLong" && m!=null && Modifier.STATIC !in m.modifiers &&
                            s?.expression is MethodInvocationTree &&
                            (tr.getElement(TreePath(TreePath(path,s),s.expression)) as? ExecutableElement)?.let { e ->
                                ownerType(e.enclosingElement) && e.simpleName.toString() in setOf("of","from")
                            }==true
                        if(eligible && !delegatedTerminal) {
                            val matching=hit(t)
                            fun approved():Pair<String,List<Edit>>? {
                                if(s==null || m==null || n==null || !binary(m,tr,owner,true) || t.typeArguments.isNotEmpty() ||
                                    !ownerType(tr.getElement(TreePath(TreePath(path,s),s.expression))))return null
                                val selection=span(s) ?:return null
                                if(f.text.substring(selection) !in spellings.map { it+"."+n })return null
                                val edits=mutableListOf<Edit>()
                                val parameterKinds=m.parameters.map { it.asType().kind }
                                val argKinds=t.arguments.map { tr.getTypeMirror(TreePath(path,it))?.kind }
                                val spec=aliases[n]
                                if(spec!=null && parameterKinds==spec.args && argKinds==spec.args &&
                                    m.returnType.kind==spec.ret && (old || n==spec.target)) {
                                    approvedQualifiers.add(s.expression)
                                    if(old)edits.add(Edit(selection.first,selection.last+1,targetType+"."+spec.target))
                                    return spec.target+":"+spec.args.joinToString(",") to edits
                                }
                                if(n !in (if(old)setOf("from","of") else setOf("of")) ||
                                    m.returnType.toString()!=owner)return null
                                val parent=path.parentPath ?:return null
                                val sel=parent.leaf as? MemberSelectTree ?:return null
                                val terminal=parent.parentPath ?:return null
                                val call=terminal.leaf as? MethodInvocationTree ?:return null
                                val pack=tr.getElement(terminal) as? ExecutableElement ?:return null
                                if(sel.expression!==t || call.methodSelect!==sel || !sel.identifier.contentEquals("asLong") ||
                                    call.arguments.isNotEmpty() || call.typeArguments.isNotEmpty() || !binary(pack,tr,owner,false) ||
                                    pack.parameters.isNotEmpty() || pack.returnType.kind!=TypeKind.LONG)return null
                                val cert=when {
                                    t.arguments.size==1 && parameterKinds==listOf(TypeKind.LONG) && argKinds==parameterKinds->"long"
                                    t.arguments.size==2 && m.parameters.map { it.asType().toString() }==listOf(chunk,"int") &&
                                        argKinds==listOf(TypeKind.DECLARED,TypeKind.INT) -> {
                                        val arg=TreePath(path,t.arguments.first())
                                        val new=arg.leaf as? NewClassTree ?:return null
                                        val c=tr.getElement(arg) as? ExecutableElement ?:return null
                                        if(!binary(c,tr,chunk,false) || c.kind!=ElementKind.CONSTRUCTOR ||
                                            c.parameters.map { it.asType().kind }!=listOf(TypeKind.INT,TypeKind.INT) ||
                                            new.arguments.size!=2 || new.typeArguments.isNotEmpty() || new.classBody!=null ||
                                            new.enclosingExpression!=null ||
                                            new.arguments.any { tr.getTypeMirror(TreePath(arg,it))?.kind!=TypeKind.INT })return null
                                        val r=span(new.identifier) ?:return null
                                        if(f.text.substring(r) !in setOf(chunk,"ChunkPos"))return null
                                        approvedQualifiers.add(new.identifier)
                                        if(old)edits.add(Edit(r.first,r.last+1,chunkDest))
                                        "chunk/int"
                                    }
                                    else->return null
                                }
                                approvedQualifiers.add(s.expression)
                                if(old)edits.add(Edit(selection.first,selection.last+1,targetType+".of"))
                                return "factory-packed:"+cert to edits
                            }
                            val a=approved()
                            hits.add(Hit(matching,a?.first,a?.second.orEmpty()))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        if((ownerType(tr.getElement(currentPath)) || ownerType(tr.getElement(currentPath),chunk)) && t !in approvedQualifiers) blocked=true
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        if((ownerType(tr.getElement(currentPath)) || ownerType(tr.getElement(currentPath),chunk)) && t !in approvedQualifiers) blocked=true
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production section-key source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production section-key source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Section-key cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }



    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected section-key profile and two independently pinned stock SDKs" }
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
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.signature==null })
                return held("Section keys require exact native primitive methods or immediate exact local factory packing; no world heights, dynamic object overload, boxing or escape")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping section-key source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.signature==null } } ||
                a.any { (p,u) -> u.hits.map { it.signature } !=
                    b.getValue(p).hits.map { it.signature } })
                return held("Emitted chunk key failed exact primitive target rebind; no source was rewritten")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Section-key input drift after proof"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Remap primitive packed section key",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed section-key proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-packed-section-key-v1"
        private const val oldType="net.minecraft.util.math.SectionPos"
        private const val targetType="net.minecraft.core.SectionPos"
        private val i=TypeKind.INT
        private val l=TypeKind.LONG
        private val aliases=linkedMapOf<String,Spec>().apply {
            fun pair(old:String,new:String,args:List<TypeKind>,ret:TypeKind) {
                val spec=Spec(new,args,ret);put(old,spec);put(new,spec)
            }
            pair("asLong","asLong",listOf(i,i,i),l)
            pair("extractX","x",listOf(l),i)
            pair("extractY","y",listOf(l),i)
            pair("extractZ","z",listOf(l),i)
            pair("withOffset","offset",listOf(l,i,i,i),l)
            pair("toChunk","blockToSectionCoord",listOf(i),i)
            pair("toWorld","sectionToBlockCoord",listOf(i),i)
            pair("mask","sectionRelative",listOf(i),i)
            pair("worldToSection","blockToSection",listOf(l),l)
            pair("toSectionColumnPos","getZeroNode",listOf(l),l)
        }
        private val routeNames=aliases.keys+setOf("from","of","aroundChunk","func_229421_b_","getAllInBox","cube","betweenClosedStream")
    }
}
