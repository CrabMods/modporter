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

/** Rebind the native enum serialization interface without dropping the authored MCP String getter. */
internal class Forge1165EnumStringContractPass(private val marker:Path):Pass {
    override val name="Forge typed enum string contract"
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
    private fun qn(t:javax.lang.model.type.TypeMirror?):String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()


    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Enum contract binding requires a full JDK" }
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
            val native=task.elements.getTypeElement(owner)
            require(native!=null && native.kind==ElementKind.INTERFACE && tr.getPath(native)==null)
            val contract=native.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
                it.simpleName.toString() in setOf("getString","getSerializedName") &&
                    it.modifiers.containsAll(setOf(Modifier.ABSTRACT,Modifier.PUBLIC)) && it.parameters.isEmpty() &&
                    qn(it.returnType)=="java.lang.String"
            } ?: error("Pinned native enum serialization contract not found")
            val getter=contract.simpleName.toString()
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length) null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun checkGetter(decl:TreePath, mt:MethodTree, e:TypeElement):Boolean {
                    val mp=TreePath(decl,mt)
                    val m=tr.getElement(mp) as? ExecutableElement ?:return false
                    if(!task.elements.overrides(m,contract,e) || m.modifiers.contains(Modifier.SYNCHRONIZED) ||
                        m.parameters.isNotEmpty() || m.typeParameters.isNotEmpty() || m.thrownTypes.isNotEmpty() ||
                        qn(m.returnType)!="java.lang.String")return false
                    val b=mt.body ?:return false
                    val r=b.statements.singleOrNull() as? ReturnTree ?:return false
                    val v=r.expression
                    if(!old && v is MethodInvocationTree && v.arguments.isEmpty() &&
                        v.typeArguments.isEmpty() && v.methodSelect.toString()=="this.getString") {
                        val target=tr.getElement(TreePath(TreePath(TreePath(mp,b),r),v)) as? ExecutableElement ?:return false
                        return target.enclosingElement==e && target.simpleName.contentEquals("getString") &&
                            qn(target.returnType)=="java.lang.String" && target.parameters.isEmpty() &&
                            target.modifiers.contains(Modifier.PUBLIC) && !target.modifiers.contains(Modifier.STATIC)
                    }
                    if(v is LiteralTree)return v.value is String
                    if(v !is MemberSelectTree || v.expression.toString()!="this")return false
                    val field=tr.getElement(TreePath(TreePath(TreePath(mp,b),r),v)) as? VariableElement ?:return false
                    return field.enclosingElement==e && field.kind==ElementKind.FIELD &&
                        field.modifiers.containsAll(setOf(Modifier.PRIVATE,Modifier.FINAL)) &&
                        !field.modifiers.contains(Modifier.STATIC) && qn(field.asType())=="java.lang.String"
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(v==owner && !t.isStatic) {
                            allowed.add(t.qualifiedIdentifier)
                            if(old) {
                                val r=span(t)
                                if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(owner)+"[ \\t]*;")))blocked=true
                                else imports.add(Edit(r.first,r.last+1,""))
                            }
                        }
                        if(t.isStatic && v.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList())); blocked=true }
                    }
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        val p=currentPath
                        val clauses=t.implementsClause.filter { qn(tr.getTypeMirror(TreePath(p,it)))==owner }
                        if(clauses.isNotEmpty()) {
                            val m=mark(t)
                            val thisEnum=tr.getElement(p) as? TypeElement
                            val clause=clauses.singleOrNull()
                            val methods=t.members.filterIsInstance<MethodTree>()
                            val authored=methods.filter { it.name.contentEquals(getter) }.singleOrNull()
                            val r=clause?.let { span(it) }
                            val rclass=span(t)
                            val colon=methods.any { old && getter=="getString" && it.name.contentEquals("getSerializedName") }
                            val annotation=authored?.modifiers?.annotations?.filter {
                                it.annotationType.toString() in setOf("Override","java.lang.Override")
                            }?.singleOrNull()
                            val annot=annotation?.let { a ->
                                val ap=TreePath(TreePath(TreePath(p,authored),authored.modifiers),a)
                                span(a).takeIf { qn(tr.getTypeMirror(TreePath(ap,a.annotationType)))=="java.lang.Override" }
                            }
                            val unitName=thisEnum?.qualifiedName?.toString()
                            if(clause!=null && r!=null && rclass!=null && t.kind==Tree.Kind.ENUM && 
                                t.implementsClause.size==1 && t.extendsClause==null && thisEnum!=null &&
                                !unitName.isNullOrBlank() && authored!=null && annot!=null && !colon &&
                                t.members.filterIsInstance<VariableTree>().none { (it.initializer as? NewClassTree)?.classBody!=null } &&
                                checkGetter(p,authored,thisEnum) &&
                                f.text.substring(r) in setOf(owner,owner.substringAfterLast('.')) &&
                                f.text[rclass.last]=='}') {
                                allowed.add(clause)
                                val edits=mutableListOf<Edit>()
                                if(old) {
                                    edits.add(Edit(r.first,r.last+1,targetType))
                                    if(getter=="getString") {
                                        val a=f.text.substring(annot)
                                        if(a !in setOf("@Override","@java.lang.Override"))blocked=true
                                        edits.add(Edit(annot.first,annot.last+1,""))
                                        edits.add(Edit(rclass.last,rclass.last,"\n    @java.lang.Override\n    public java.lang.String getSerializedName() { return this.getString(); }\n"))
                                    }
                                }
                                hits.add(Hit(m,unitName,edits))
                            } else hits.add(Hit(m,null,emptyList()))
                        }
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
                    fun use(t:Tree) {
                        if(tr.getElement(currentPath)==native && t !in allowed) {
                            blocked=true
                            hits.add(Hit(mark(t),null,emptyList()))
                        }
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        use(t); super.visitMemberSelect(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        use(t); super.visitIdentifier(t,x)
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
                require(!Files.isSymbolicLink(f)) { "Redirected production enum-string-contract source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production enum-string-contract source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Legacy-format cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected enum-string-contract profile and two independently pinned stock SDKs" }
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
                return held("Native enum contract requires one closed exact implementation and no old interface/codec uses outside the implements clause")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping enum-string-contract source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted enum did not rebind to the exact target serialization interface and String getter")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Legacy formatting proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind native enum serialization and retain the existing authored getter",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed enum-string-contract proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-enum-string-contract-v1"
        private const val oldType="net.minecraft.util.IStringSerializable"
        private const val targetType="net.minecraft.util.StringRepresentable"
    }
}
