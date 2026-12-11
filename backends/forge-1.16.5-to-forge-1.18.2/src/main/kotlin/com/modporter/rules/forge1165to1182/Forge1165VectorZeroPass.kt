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

/** Preserve stock zero identity and value equality without moving an open vector ABI. */
internal class Forge1165VectorZeroPass(private val marker:Path):Pass {
    override val name="Forge typed native zero vector observation"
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
            val portalOwner=if(old)"net.minecraft.block.PortalInfo" else portalTarget
            val portal=requireNotNull(task.elements.getTypeElement(portalOwner))
            val motion=if(portal.enclosedElements.any { it.simpleName.contentEquals("motion") }) "motion" else "speed"
            require(native.kind==ElementKind.CLASS && portal.kind==ElementKind.CLASS &&
                tr.getPath(native)==null && tr.getPath(portal)==null)
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val kind:String,val nodes:List<Tree>,val edits:List<Edit>,val hasZero:Boolean)
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun select(t:Tree,texts:Set<String>,to:String):Edit?=span(t)?.let {
                    if(f.text.substring(it) in texts)Edit(it.first,it.last+1,to) else null
                }
                fun typeNames(type:String)=setOf(type,type.substringAfterLast('.'))
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(t:TreePath):TreePath {
                    var p=t
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun same(t:javax.lang.model.type.TypeMirror?,e:TypeElement)=t!=null && task.types.isSameType(t,e.asType())
                fun numeric(p:TreePath,expr:ExpressionTree,allowed:Set<TypeKind>)=
                    tr.getTypeMirror(TreePath(p,expr))?.kind in allowed
                fun zero(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    val m=p.leaf as? MemberSelectTree ?:return null
                    val field=tr.getElement(p) as? VariableElement ?:return null
                    if(field.enclosingElement!=native || field.kind!=ElementKind.FIELD ||
                        !field.simpleName.contentEquals("ZERO") || !same(field.asType(),native) ||
                        !field.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        tr.getElement(TreePath(p,m.expression))!=native)return null
                    val edit=select(m.expression,typeNames(owner),targetType) ?:return null
                    return Fact("zero",listOf(m,m.expression),if(old)listOf(edit)else emptyList(),true)
                }
                fun fresh(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree ?:return null
                    val ctor=tr.getElement(p) as? ExecutableElement ?:return null
                    if(ctor.enclosingElement!=native || ctor.kind!=ElementKind.CONSTRUCTOR || !ctor.modifiers.contains(Modifier.PUBLIC) ||
                        ctor.parameters.map { it.asType().kind }!=List(3){TypeKind.DOUBLE} || c.arguments.size!=3 ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                        !c.arguments.all { numeric(p,it,numbers) })return null
                    val edit=select(c.identifier,typeNames(owner),targetType) ?:return null
                    return Fact("new",listOf(c.identifier),if(old)listOf(edit)else emptyList(),false)
                }
                fun portalView(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    val v=p.leaf as? MemberSelectTree ?:return null
                    val field=tr.getElement(p) as? VariableElement ?:return null
                    if(field.enclosingElement!=portal || field.kind!=ElementKind.FIELD || !same(field.asType(),native) ||
                        !field.simpleName.contentEquals(motion) ||
                        !field.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) ||
                        field.modifiers.contains(Modifier.STATIC))return null
                    val cp=unwrap(TreePath(p,v.expression))
                    val c=cp.leaf as? NewClassTree ?:return null
                    val ctor=tr.getElement(cp) as? ExecutableElement ?:return null
                    if(ctor.enclosingElement!=portal || ctor.kind!=ElementKind.CONSTRUCTOR ||
                        !ctor.modifiers.contains(Modifier.PUBLIC) ||
                        ctor.parameters.size!=4 || !same(ctor.parameters[0].asType(),native) ||
                        !same(ctor.parameters[1].asType(),native) ||
                        ctor.parameters.drop(2).map { it.asType().kind }!=List(2){TypeKind.FLOAT} ||
                        c.arguments.size!=4 || c.classBody!=null || c.enclosingExpression!=null ||
                        c.typeArguments.isNotEmpty() || !c.arguments.drop(2).all { numeric(cp,it,angles) })return null
                    val posFact=fresh(TreePath(cp,c.arguments[0])) ?:zero(TreePath(cp,c.arguments[0])) ?:return null
                    val vel=zero(TreePath(cp,c.arguments[1])) ?:return null
                    val typeEdit=select(c.identifier,typeNames(portalOwner),portalTarget) ?:return null
                    val range=span(v) ?:return null
                    if(!f.text.substring(range).endsWith("."+motion))return null
                    val rename=Edit(range.last+1-motion.length,range.last+1,"speed")
                    return Fact("portal-"+posFact.kind,listOf(c.identifier,v)+posFact.nodes+vel.nodes,
                        if(old)listOf(typeEdit,rename)+posFact.edits+vel.edits else emptyList(),true)
                }
                fun operand(p:TreePath,allowNull:Boolean):Fact?=zero(p)?:fresh(p)?:portalView(p)?:
                    if(allowNull && unwrap(p).leaf.kind==Tree.Kind.NULL_LITERAL)
                        Fact("null",emptyList(),emptyList(),false) else null
                fun match(t:Tree,kind:String,vararg facts:Fact?) {
                    if(facts.any { it==null })return
                    val found=facts.filterNotNull()
                    if(found.none { it.hasZero })return
                    for(x in found)x.nodes.forEach { allowed.add(it) }
                    hits.add(Hit(mark(t),kind+":"+found.joinToString(","){it.kind},found.flatMap { it.edits }))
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
                        if(!t.isStatic && old && n in setOf(owner,portalOwner)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && (n.startsWith(owner+".") || n.startsWith(portalOwner+"."))) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitBinary(t:BinaryTree,x:Unit) {
                        val p=currentPath
                        if(t.kind in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO))
                            match(t,t.kind.name,operand(TreePath(p,t.leftOperand),true),operand(TreePath(p,t.rightOperand),true))
                        super.visitBinary(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(e?.enclosingElement==native && e.simpleName.contentEquals("equals") &&
                                e.returnType.kind==TypeKind.BOOLEAN && e.parameters.singleOrNull()?.asType()?.toString()=="java.lang.Object" &&
                                e.modifiers.contains(Modifier.PUBLIC) && !e.modifiers.contains(Modifier.STATIC) &&
                                t.typeArguments.isEmpty() && t.arguments.size==1)
                                match(t,"equals",operand(TreePath(sp,s.expression),false),
                                    operand(TreePath(p,t.arguments.single()),true))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath)
                        val p=currentPath
                        val e=tr.getElement(p) as? VariableElement
                        if(e?.enclosingElement==native && e.kind==ElementKind.FIELD && e.simpleName.toString() in coordinates &&
                            e.asType().kind==TypeKind.DOUBLE && e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) &&
                            !e.modifiers.contains(Modifier.STATIC)) {
                            val fact=operand(TreePath(p,t.expression),false)
                            if(fact?.hasZero==true) {
                                match(t,e.simpleName.toString(),fact)
                                allowed.add(t)
                            }
                        }
                        super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==native || e==portal || e is VariableElement && e.enclosingElement in setOf(native,portal)) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(owner,portalOwner) } ?:
                        scanned.firstOrNull { it.leaf.toString() in setOf(owner,portalOwner) }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production vector-zero source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production vector-zero source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Vector-zero cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected vector-zero profile and two independently pinned stock SDKs" }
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
                return held("Closed ZERO observation requires proved stock identity/equality or scalar data, without subtype, world or vector escape")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping vector-zero source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted ZERO observation did not rebind to the same closed native operands and observer")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Vector-zero proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind the exact native zero-vector singleton and closed observation",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed vector-zero proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-vector-zero-v1"
        private const val oldType="net.minecraft.util.math.vector.Vector3d"
        private const val targetType="net.minecraft.world.phys.Vec3"
        private const val portalTarget="net.minecraft.world.level.portal.PortalInfo"
        private val angles=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT)
        private val numbers=angles+TypeKind.DOUBLE
        private val coordinates=setOf("x","y","z")
    }
}
