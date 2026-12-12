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

/** Preserve the persisted dye ID lookup and WHITE fallback, not ordinal or item/render logic. */
internal class Forge1165DyeDataIdPass(private val marker:Path):Pass {
    override val name="Forge typed native dye data ID"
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
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val enumType=requireNotNull(task.elements.getTypeElement("java.lang.Enum"))
            val serialized=if(native.enclosedElements.any { it.simpleName.contentEquals("getTranslationKey") }) "getTranslationKey" else "getName"
            require(native.kind==ElementKind.ENUM && tr.getPath(native)==null && tr.getPath(enumType)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                data class Local(val variable:VariableElement,val method:MethodTree,val ordinal:Int)
                val locals=linkedMapOf<VariableElement,Local>()
                val observed=linkedSetOf<VariableElement>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun method(start:TreePath):MethodTree? {
                    var p:TreePath?=start
                    while(p!=null) {
                        when(val t=p.leaf){
                            is MethodTree -> return t
                            is ClassTree,is LambdaExpressionTree -> return null
                        }
                        p=p.parentPath
                    }
                    return null
                }
                fun lookup(p:TreePath):Pair<MemberSelectTree,Edit>? {
                    val call=p.leaf as? MethodInvocationTree ?:return null
                    val s=call.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val r=span(s.expression) ?:return null
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(e.enclosingElement!=native || tr.getElement(TreePath(sp,s.expression))!=native ||
                        !s.identifier.contentEquals("byId") || !e.simpleName.contentEquals("byId") ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
                        e.parameters.singleOrNull()?.asType()?.kind!=TypeKind.INT ||
                        !task.types.isSameType(e.returnType,native.asType()) ||
                        call.typeArguments.isNotEmpty() || call.arguments.size!=1 ||
                        tr.getTypeMirror(TreePath(p,call.arguments.single()))?.kind !in primitiveIds ||
                        f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return s to Edit(r.first,r.last+1,targetType)
                }
                fun observer(e:ExecutableElement?,call:MethodInvocationTree?):String? {
                    if(e==null || call==null || e.parameters.isNotEmpty() || call.arguments.isNotEmpty() ||
                        call.typeArguments.isNotEmpty() || Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers)return null
                    return when {
                        e.enclosingElement==enumType && e.simpleName.contentEquals("name") && e.returnType.toString()=="java.lang.String" -> "enum-name"
                        e.enclosingElement==native && e.simpleName.contentEquals("getId") && e.returnType.kind==TypeKind.INT -> "id"
                        e.enclosingElement==native && e.simpleName.contentEquals(serialized) && e.returnType.toString()=="java.lang.String" -> "bare-name"
                        else -> null
                    }
                }
                fun rename(s:MemberSelectTree):Edit? {
                    val r=span(s) ?:return null
                    return if(f.text.substring(r).endsWith("."+serialized)) Edit(r.last+1-serialized.length,r.last+1,"getName") else null
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        val p=currentPath
                        val e=tr.getElement(p) as? VariableElement
                        if(e!=null && task.types.isSameType(e.asType(),native.asType())) {
                            val here=method(p)
                            val init=t.initializer?.let { lookup(TreePath(p,it)) }
                            val name=t.type
                            val r=name?.let(::span)
                            if(e.kind==ElementKind.LOCAL_VARIABLE && here!=null && init!=null && name!=null && r!=null &&
                                tr.getElement(TreePath(p,name))==native &&
                                f.text.substring(r) in setOf(owner,owner.substringAfterLast('.'))) {
                                val l=Local(e,here,locals.size)
                                locals[e]=l
                                allowed.add(name)
                                hits.add(Hit(mark(t),"local:${l.ordinal}",if(old)listOf(Edit(r.first,r.last+1,targetType))else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val rp=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val local=locals[tr.getElement(rp)]
                            val match=lookup(p)
                            val nested=lookup(rp)
                            if(match!=null) {
                                val up=p.parentPath
                                val variable=up?.leaf as? VariableTree
                                val storage=if(variable?.initializer===t)locals[tr.getElement(up)]else null
                                val view=up?.leaf as? MemberSelectTree
                                val call=up?.parentPath?.leaf as? MethodInvocationTree
                                val kind=if(view?.expression===t && call?.methodSelect===view)
                                    observer(tr.getElement(up) as? ExecutableElement,call) else null
                                val edit=if(kind=="bare-name" && view!=null)rename(view)else null
                                if(storage!=null || kind!=null && (kind!="bare-name" || edit!=null)) {
                                    allowed.add(match.first.expression)
                                    hits.add(Hit(mark(t),if(storage!=null)"lookup-local:${storage.ordinal}" else "lookup-$kind",
                                        if(old)listOfNotNull(match.second,edit?.takeIf { serialized!="getName" })else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            } else if(nested!=null) {
                                if(observer(e,t)==null)hits.add(Hit(mark(t),null,emptyList()))
                            } else if(local!=null) {
                                val kind=observer(e,t)
                                val edit=if(kind=="bare-name")rename(s)else null
                                if(s.expression is IdentifierTree && method(p)===local.method &&
                                    kind!=null && (kind!="bare-name" || edit!=null)) {
                                    allowed.add(s.expression);observed.add(local.variable)
                                    hits.add(Hit(mark(t),"local-view:${local.ordinal}:$kind",
                                        if(old && edit!=null && serialized!="getName")listOf(edit)else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            } else if(e?.enclosingElement==native || tr.getElement(rp)==native) {
                                hits.add(Hit(mark(t),null,emptyList()))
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
                if(locals.keys.any { it !in observed })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e in locals || e is VariableElement && e.enclosingElement==native) && p.leaf !in allowed) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production dye-data-id source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production dye-data-id source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Dye-data-id cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected dye-data-id profile and two independently pinned stock SDKs" }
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
                return held("Dye ID requires exact native byId and scalar ID/name observations; enum escape, ordinal, null and different color paths are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping dye-data-id source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted dye ID did not rebind to the same native lookup and scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Dye-data-id proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind the canonical native dye ID and retain its WHITE fallback and bare name",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed dye-data-id proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-dye-data-id-v1"
        private const val oldType="net.minecraft.item.DyeColor"
        private const val targetType="net.minecraft.world.item.DyeColor"
        private val primitiveIds=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
    }
}
