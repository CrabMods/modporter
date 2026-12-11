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
import javax.lang.model.element.NestingKind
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

/** Rebind a fresh vanilla weighted draw with bounded positive fixed entries and unchanged authored payload. */
internal class Forge1165WeightedChoicePass(private val marker:Path):Pass {
    override val name="Forge typed weighted choice"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Entry(val type:TypeElement,val payload:VariableElement,val constructor:ExecutableElement)
    private data class Edit(val start:Int,val end:Int,val replacement:String)
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private fun qn(t:javax.lang.model.type.TypeMirror?):String? =
        ((t as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString()








    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val c=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val d=DiagnosticCollector<JavaFileObject>()
        c.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=c.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val base=if(old)oldEntry else targetEntry
            val native=task.elements.getTypeElement(owner)
            val nativeBase=task.elements.getTypeElement(base)
            require(native?.kind==ElementKind.CLASS && nativeBase?.kind==ElementKind.CLASS &&
                tr.getPath(native)==null && tr.getPath(nativeBase)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val classes=linkedMapOf<TypeElement,Entry>()
                val usedEntries=linkedSetOf<TypeElement>()
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun nominal(p:TreePath,e:TypeElement,allowedSpelling:Set<String>,to:String):Pair<Tree,Edit>? {
                    val r=span(p.leaf)?:return null
                    if(tr.getElement(p)!=e || f.text.substring(r) !in allowedSpelling)return null
                    return p.leaf to Edit(r.first,r.last+1,to)
                }
                fun include(plans:List<Pair<Tree,Edit>>,tail:List<Edit> =emptyList()):List<Edit> {
                    allowed.addAll(plans.map { it.first })
                    return if(old)plans.map { it.second }+tail else emptyList()
                }
                fun entryInfo(p:TreePath,t:ClassTree,e:TypeElement):Entry? {
                    if(t.kind!=Tree.Kind.CLASS || e.nestingKind!=NestingKind.MEMBER ||
                        e.modifiers!=setOf(Modifier.PRIVATE,Modifier.FINAL,Modifier.STATIC) ||
                        t.typeParameters.isNotEmpty() || t.implementsClause.isNotEmpty() || t.modifiers.annotations.isNotEmpty())return null
                    val field=t.members.filterIsInstance<VariableTree>().singleOrNull()?:return null
                    val mt=t.members.filterIsInstance<MethodTree>().singleOrNull()?:return null
                    if(t.members.size!=2 || !mt.name.contentEquals("<init>") || mt.parameters.size!=2 ||
                        mt.getThrows().isNotEmpty() || mt.typeParameters.isNotEmpty())return null
                    val pe=tr.getElement(TreePath(p,field)) as? VariableElement ?:return null
                    if(pe.kind!=ElementKind.FIELD || pe.enclosingElement!=e || Modifier.FINAL !in pe.modifiers ||
                        Modifier.STATIC in pe.modifiers || field.initializer!=null)return null
                    val typ=pe.asType()
                    val et=(typ as? DeclaredType)?.asElement() as? TypeElement
                    if(!typ.kind.isPrimitive && qn(typ)!="java.lang.String" && !(et?.kind==ElementKind.ENUM && tr.getPath(et)!=null))return null
                    val mp=TreePath(p,mt)
                    val cm=tr.getElement(mp) as? ExecutableElement ?:return null
                    if(cm.enclosingElement!=e || cm.parameters.size!=2 || !task.types.isSameType(cm.parameters[0].asType(),typ) ||
                        cm.parameters[1].asType().kind!=TypeKind.INT || cm.isVarArgs)return null
                    val body=mt.body ?:return null
                    val statements=body.statements
                    val xs=(statements.firstOrNull() as? ExpressionStatementTree)?:return null
                    val x=xs.expression as? MethodInvocationTree ?:return null
                    val asStmt=statements.getOrNull(1) as? ExpressionStatementTree ?:return null
                    val assign=asStmt.expression as? AssignmentTree ?:return null
                    val left=assign.variable as? MemberSelectTree ?:return null
                    if(statements.size!=2 || x.methodSelect.toString()!="super" ||
                        x.arguments.size!=1 || left.expression.toString()!="this" ||
                        assign.expression !is IdentifierTree || x.arguments.single() !is IdentifierTree)return null
                    val bodyPath=TreePath(mp,body)
                    val xp=TreePath(TreePath(bodyPath,xs),x)
                    val ap=TreePath(TreePath(bodyPath,asStmt),assign)
                    val m=tr.getElement(xp) as? ExecutableElement ?:return null
                    if(m.enclosingElement!=nativeBase || m.kind!=ElementKind.CONSTRUCTOR ||
                        m.parameters.map { it.asType().kind }!=listOf(TypeKind.INT) || Modifier.PUBLIC !in m.modifiers ||
                        tr.getElement(TreePath(xp,x.arguments.single()))!=cm.parameters[1] ||
                        tr.getElement(TreePath(ap,left))!=pe ||
                        tr.getElement(TreePath(ap,assign.expression))!=cm.parameters[0])return null
                    return Entry(e,pe,cm)
                }
                fun observe(p:TreePath):Pair<Entry,TreePath>? {
                    var parent=p.parentPath ?:return null
                    var seen=p.leaf
                    if(!old) {
                        val qualifier=parent.leaf as? MemberSelectTree ?:return null
                        val pr=parent.parentPath?:return null
                        val inv=pr.leaf as? MethodInvocationTree ?:return null
                        val m=tr.getElement(parent) as? ExecutableElement ?:return null
                        if(qualifier.expression!==seen || !qualifier.identifier.contentEquals("orElseThrow") ||
                            inv.methodSelect!==qualifier || inv.arguments.isNotEmpty() || inv.typeArguments.isNotEmpty() ||
                            (m.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.util.Optional")!=true ||
                            m.parameters.isNotEmpty() || tr.getPath(m.enclosingElement)!=null)return null
                        seen=inv
                        parent=pr.parentPath?:return null
                    }
                    val field=parent.leaf as? MemberSelectTree ?:return null
                    if(field.expression!==seen)return null
                    val e=tr.getElement(parent) as? VariableElement ?:return null
                    val entry=classes[e.enclosingElement]?:return null
                    if(e!=entry.payload)return null
                    val use=parent.parentPath?.leaf
                    if(use is AssignmentTree && use.variable===field ||
                        use is CompoundAssignmentTree && use.variable===field ||
                        use is UnaryTree && use.kind in setOf(Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.POSTFIX_DECREMENT,
                            Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT))return null
                    return entry to parent
                }
                fun deck(p:TreePath,entry:Entry):Pair<List<Tree>,List<Int>>? {
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val sel=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,sel)
                    val m=tr.getElement(sp) as? ExecutableElement ?:return null
                    if((m.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.util.Arrays")!=true ||
                        tr.getElement(TreePath(sp,sel.expression))!=m.enclosingElement ||
                        !m.simpleName.contentEquals("asList") || !m.isVarArgs || t.typeArguments.isNotEmpty() ||
                        Modifier.STATIC !in m.modifiers || tr.getPath(m.enclosingElement)!=null || qn(m.returnType)!="java.util.List" ||
                        t.arguments.size !in 1..128)return null
                    val names=mutableListOf<Tree>();val weights=mutableListOf<Int>()
                    var total=0L
                    for(a in t.arguments) {
                        val n=a as? NewClassTree ?:return null
                        val np=TreePath(p,n)
                        val con=tr.getElement(np) as? ExecutableElement ?:return null
                        val w=(n.arguments.getOrNull(1) as? LiteralTree)?.value as? Int ?:return null
                        if(con!=entry.constructor || n.arguments.size!=2 ||
                            tr.getElement(TreePath(np,n.identifier))!=entry.type || n.classBody!=null ||
                            n.enclosingExpression!=null || n.typeArguments.isNotEmpty() || w<=0)return null
                        total+=w
                        if(total>Int.MAX_VALUE)return null
                        names.add(n.identifier);weights.add(w)
                    }
                    return names to weights
                }
                fun exactRandom(p:TreePath):Boolean {
                    val t=p.leaf as? NewClassTree ?:return false
                    val e=tr.getElement(p) as? ExecutableElement ?:return false
                    return e.kind==ElementKind.CONSTRUCTOR &&
                        (e.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals("java.util.Random")==true &&
                        tr.getElement(TreePath(p,t.identifier))==e.enclosingElement && tr.getPath(e.enclosingElement)==null &&
                        e.parameters.map{it.asType().kind}==listOf(TypeKind.LONG) && t.arguments.size==1 &&
                        t.arguments.single() is LiteralTree && t.classBody==null && t.enclosingExpression==null &&
                        t.typeArguments.isEmpty()
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        val p=currentPath
                        val e=tr.getElement(p) as? TypeElement
                        val ext=t.extendsClause
                        if(e!=null && ext!=null && tr.getElement(TreePath(p,ext))==nativeBase)
                            entryInfo(p,t,e)?.let { classes[e]=it }
                        super.visitClass(t,x)
                    }
                }.scan(u,Unit)
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        val p=currentPath;val e=tr.getElement(p) as? TypeElement
                        val ext=t.extendsClause
                        if(e!=null && ext!=null && tr.getElement(TreePath(p,ext))==nativeBase) {
                            val a=entryInfo(p,t,e)
                            val q=nominal(TreePath(p,ext),nativeBase,
                                if(old)setOf(oldEntry,"WeightedRandom.Item") else setOf(targetEntry,"WeightedEntry.IntrusiveBase"),
                                targetEntry)
                            if(a!=null && q!=null) {
                                classes[e]=a
                                (ext as? MemberSelectTree)?.let { allowed.add(it.expression) }
                                hits.add(Hit(mark(t),"entry:"+e.simpleName,include(listOf(q))))
                            } else hits.add(Hit(mark(t),null,emptyList()))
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
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) { hits.add(Hit(mark(t),null,emptyList()));blocked=true }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel)
                            val m=tr.getElement(sp) as? ExecutableElement
                            if(m?.enclosingElement==native || tr.getElement(TreePath(sp,sel.expression))==native) {
                                val q=nominal(TreePath(sp,sel.expression),native,setOf(owner,"WeightedRandom"),targetType)
                                val obs=observe(p)
                                val shape=if(obs!=null)t.arguments.getOrNull(1)?.let { deck(TreePath(p,it),obs.first) }else null
                                val span=span(t)
                                if(m!=null && m.enclosingElement==native && q!=null && shape!=null && span!=null &&
                                    m.simpleName.contentEquals("getRandomItem") &&
                                    m.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    m.parameters.map { qn(it.asType()) }==listOf("java.util.Random","java.util.List") &&
                                    t.arguments.size==2 && t.typeArguments.isEmpty() && exactRandom(TreePath(p,t.arguments[0])) &&
                                    (if(old)m.returnType.kind==TypeKind.TYPEVAR else qn(m.returnType)=="java.util.Optional")) {
                                    allowed.addAll(shape.first)
                                    usedEntries.add(requireNotNull(obs).first.type)
                                    hits.add(Hit(mark(t),"deck:"+shape.second.joinToString(",")+":"+requireNotNull(obs).first.payload.simpleName,
                                        include(listOf(q),listOf(Edit(span.last+1,span.last+1,".orElseThrow()")))))
                                } else hits.add(Hit(mark(t),null,emptyList()))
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
                if(classes.keys.any { it !in usedEntries })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e==nativeBase || e in classes) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                    if(e is VariableElement && (e.enclosingElement==nativeBase || e.modifiers.contains(Modifier.STATIC) &&
                        e.enclosingElement==native)) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && d.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(hint!=null) { blocked=true;hits.add(Hit(mark(hint),null,emptyList())) }
                }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production weighted-choice source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production weighted-choice source: $f"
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
            require(parts.size==3 && parts[0]==profile) { "Expected weighted-choice profile and two independently pinned stock SDKs" }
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
                return held("Weighted choice requires freshly seeded stock Random, positive bounded fixed weights, a private entry, and only its matching authored payload")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping weighted-choice source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted weighted draw did not rebind to the same native draw and authored payload")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Weighted choice proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact local native weighted draw preserving authored payload and RNG",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed weighted-choice proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-weighted-choice-v1"
        private const val oldEntry="net.minecraft.util.WeightedRandom.Item"
        private const val targetEntry="net.minecraft.util.random.WeightedEntry.IntrusiveBase"
        private const val oldType="net.minecraft.util.WeightedRandom"
        private const val targetType="net.minecraft.util.random.WeightedRandom"
    }
}
