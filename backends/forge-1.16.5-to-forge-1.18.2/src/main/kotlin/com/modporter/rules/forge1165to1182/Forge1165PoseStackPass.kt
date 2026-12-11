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

/** Rebind balanced, nonescaping CPU pose stacks without treating rendering callbacks as local transformations. */
internal class Forge1165PoseStackPass(private val marker:Path):Pass {
    override val name="Forge typed closed CPU pose stack"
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

    private data class Origin(val block:BlockTree,val start:Int,val ordinal:Int) {
        val exponents=mutableListOf(0)
        val used=mutableListOf<Int>()
    }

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
            val stack=requireNotNull(task.elements.getTypeElement(owner))
            require(stack.kind==ElementKind.CLASS && tr.getPath(stack)==null)
            val names=setOf(owner,owner.substringAfterLast('.'))
            val mcp=old && stack.enclosedElements.any { it.simpleName.contentEquals("push") }
            val push=if(mcp)"push" else "pushPose"
            val pop=if(mcp)"pop" else "popPose"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val origins=linkedMapOf<VariableElement,Origin>()
                var blocked=u.packageName?.toString()?.let { it=="com" || it=="com.mojang" || it.startsWith("com.mojang.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(p0:TreePath):TreePath {
                    var p=p0
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun whole(p0:TreePath):TreePath {
                    var p=p0
                    while((p.parentPath?.leaf as? ParenthesizedTree)?.expression===p.leaf)p=p.parentPath
                    return p
                }
                fun numericConstant(p0:TreePath,depth:Int=0):Double? {
                    if(depth>16)return null
                    val p=unwrap(p0)
                    return when(val x=p.leaf) {
                        is LiteralTree -> (x.value as? Number)?.toDouble()
                        is IdentifierTree -> ((tr.getElement(p) as? VariableElement)?.constantValue as? Number)?.toDouble()
                        is UnaryTree -> {
                            if(x.kind !in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS))return null
                            val v=numericConstant(TreePath(p,x.expression),depth+1)?:return null
                            if(x.kind==Tree.Kind.UNARY_MINUS)-v else v
                        }
                        else -> null
                    }
                }
                fun translated(p:TreePath):Boolean {
                    val v=tr.getTypeMirror(p)?.kind ?:return false
                    if(v in ints)return true
                    if(v!=TypeKind.DOUBLE && v!=TypeKind.FLOAT)return false
                    val n=numericConstant(p) ?:return false
                    return n==0.0 || kotlin.math.abs(n) in 1e-20..1e20
                }
                fun scaleExponent(p:TreePath):Int? {
                    val k=tr.getTypeMirror(p)?.kind ?:return null
                    if(k!=TypeKind.FLOAT && k !in ints)return null
                    val v=numericConstant(p) ?:return null
                    return (-4..4).firstOrNull { java.lang.Math.scalb(1.0,it)==v }
                }
                fun moveType(t:Tree):Edit? {
                    val r=span(t) ?:return null
                    if(f.text.substring(r) !in names)return null
                    return Edit(r.first,r.last+1,targetType)
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("com"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("com"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val name=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && name.substringAfterLast('.')=="com")blocked=true
                        if(old && !t.isStatic && name==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(owner)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && name.startsWith(owner+"."))blocked=true
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("com"))blocked=true
                        val p=currentPath
                        val v=tr.getElement(p) as? VariableElement
                        if(v!=null && task.types.isSameType(v.asType(),stack.asType())) {
                            val parent=p.parentPath?.leaf as? BlockTree
                            val init=t.initializer?.let { unwrap(TreePath(p,it)) }
                            val call=init?.leaf as? NewClassTree
                            val e=init?.let { tr.getElement(it) as? ExecutableElement }
                            val decl=t.type?.let(::moveType)
                            val ctor=call?.identifier?.let(::moveType)
                            if(v.kind==ElementKind.LOCAL_VARIABLE && parent!=null && call!=null && e?.enclosingElement==stack &&
                                e.kind==ElementKind.CONSTRUCTOR && Modifier.PUBLIC in e.modifiers && e.parameters.isEmpty() &&
                                call.classBody==null && call.enclosingExpression==null && call.typeArguments.isEmpty() && call.arguments.isEmpty() &&
                                decl!=null && ctor!=null && tr.getElement(TreePath(p,t.type))==stack) {
                                val origin=Origin(parent,parent.statements.indexOf(t),origins.size)
                                origins[v]=origin
                                origin.used.add(origin.start)
                                allowed.add(t.type);allowed.add(call.identifier)
                                hits.add(Hit(mark(t),"stack:${origin.ordinal}",if(old)listOf(decl,ctor)else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null) {
                            val sp=TreePath(p,sel)
                            val r=unwrap(TreePath(sp,sel.expression))
                            val e=tr.getElement(sp) as? ExecutableElement
                            val o=origins[tr.getElement(r)]
                            if(e?.enclosingElement==stack || task.types.isSameType(tr.getTypeMirror(r),stack.asType()) || o!=null) {
                                fun operation():Pair<String,List<Edit>>? {
                                    if(o==null || e?.enclosingElement!=stack || Modifier.PUBLIC !in e.modifiers ||
                                        Modifier.STATIC in e.modifiers || !sel.identifier.contentEquals(e.simpleName) ||
                                        t.typeArguments.isNotEmpty() || e.parameters.size!=t.arguments.size)return null
                                    val x=whole(p)
                                    val statement=x.parentPath ?:return null
                                    if(statement.parentPath?.leaf!==o.block)return null
                                    val n=o.block.statements.indexOf(statement.leaf)
                                    if(n<=o.start || o.used.size>=65)return null
                                    val input=sel.identifier.toString()
                                    val prev=o.exponents.size
                                    val dest=when(input) {
                                        push -> {
                                            if(!e.parameters.isEmpty() || e.returnType.kind!=TypeKind.VOID ||
                                                (statement.leaf as? ExpressionStatementTree)?.expression!==x.leaf || prev>=16)return null
                                            o.exponents.add(o.exponents.last())
                                            "pushPose"
                                        }
                                        pop -> {
                                            if(!e.parameters.isEmpty() || e.returnType.kind!=TypeKind.VOID ||
                                                (statement.leaf as? ExpressionStatementTree)?.expression!==x.leaf || prev<=1)return null
                                            o.exponents.removeAt(o.exponents.lastIndex)
                                            "popPose"
                                        }
                                        "translate" -> {
                                            if(e.parameters.map { it.asType().kind }!=List(3){TypeKind.DOUBLE} ||
                                                e.returnType.kind!=TypeKind.VOID || (statement.leaf as? ExpressionStatementTree)?.expression!==x.leaf ||
                                                t.arguments.any { !translated(TreePath(p,it)) })return null
                                            "translate"
                                        }
                                        "scale" -> {
                                            if(e.parameters.map { it.asType().kind }!=List(3){TypeKind.FLOAT} ||
                                                e.returnType.kind!=TypeKind.VOID || (statement.leaf as? ExpressionStatementTree)?.expression!==x.leaf)return null
                                            val values=t.arguments.map { scaleExponent(TreePath(p,it)) ?:return null }
                                            val next=o.exponents.last()+values.first()
                                            if(values.distinct().size!=1 || next !in -32..32)return null
                                            o.exponents[o.exponents.lastIndex]=next
                                            "scale"
                                        }
                                        "clear" -> {
                                            if(e.parameters.isNotEmpty() || e.returnType.kind!=TypeKind.BOOLEAN)return null
                                            val used=when(val t0=statement.leaf) {
                                                is ReturnTree -> t0.expression===x.leaf
                                                is VariableTree -> t0.initializer===x.leaf && (tr.getElement(statement) as? VariableElement)?.asType()?.kind==TypeKind.BOOLEAN
                                                else -> false
                                            }
                                            if(!used)return null
                                            "clear"
                                        }
                                        else -> return null
                                    }
                                    val rename=if(old && dest!=input) {
                                        val sr=span(sel)?:return null
                                        if(!f.text.substring(sr).endsWith(".$input"))return null
                                        listOf(Edit(sr.last+1-input.length,sr.last+1,dest))
                                    }else emptyList()
                                    o.used.add(n)
                                    val fingerprint="${o.ordinal}:$dest:$prev:${o.exponents.size}"
                                    return fingerprint to rename
                                }
                                val found=operation()
                                if(found==null)hits.add(Hit(mark(t),null,emptyList()))
                                else {
                                    allowed.add(r.leaf)
                                    hits.add(Hit(mark(t),found.first,found.second))
                                }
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
                    if((e==stack || e in origins || e is VariableElement && e.enclosingElement==stack) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(origins.values.any { it.exponents.size!=1 || it.used.size<2 ||
                    it.used.zipWithNext().any { (x,y)->y!=x+1 } })blocked=true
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
                require(!Files.isSymbolicLink(f)) { "Redirected production pose-stack source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production pose-stack source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Pose-stack cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected pose-stack profile and two independently pinned stock SDKs" }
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
                return held("Pose stacks require a fresh contiguous local sequence, balanced pushes and pops, finite bounded translations and uniform power-of-two scale; callbacks, matrix exports and rotations remain unchanged")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping pose-stack source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted CPU pose stack did not preserve exact scope depth, primitive transforms and native descriptor")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Pose-stack proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind the balanced closed CPU pose stack without changing transforms or exporting mutable matrices",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed pose-stack proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-pose-stack-v1"
        private const val oldType="com.mojang.blaze3d.matrix.MatrixStack"
        private const val targetType="com.mojang.blaze3d.vertex.PoseStack"
        private val ints=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
    }
}
