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

/** Remap only direct boxed enhanced-for traversal while preserving native cursor semantics. */
internal class Forge1165BlockRangePass(private val marker: Path, private val streamMode: Boolean=false) : Pass {
    override val name = if(streamMode) "Forge typed bounded BlockPos stream" else "Forge typed closed BlockPos range"
    private val active=if(streamMode) streamProfile else profile
    override val order = 99
    override val registeredRuleIds = setOf(active)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val replacement: String)
    private data class Snapshot(val file: Path, val text: String) {
        fun asInput() = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean) = text
        }
    }
    private data class Endpoint(val changed: List<Edit>, val origin: VariableElement? = null, val use: Tree? = null)
    private data class Hit(
        val outcome: RuleExecution.Match,
        val cursor: VariableElement? = null,
        val loop: EnhancedForLoopTree? = null,
        val changed: List<Edit> = emptyList(),
        val endpoints: List<Endpoint> = emptyList(),
        var reads: Int = 0,
        var escaped: Boolean = false,
        val streamShape: String? = null,
    )
    private data class FileResult(val hits: List<Hit>, val imports: List<Edit>, val blocked: Boolean)

    private fun qn(m: javax.lang.model.type.TypeMirror?): String? =
        (((m as? DeclaredType)?.asElement()) as? TypeElement)?.qualifiedName?.toString()
    private fun binary(m: ExecutableElement?, trees: Trees, owner: String): Boolean {
        if (m == null) return false
        val t = m.enclosingElement as? TypeElement ?: return false
        return t.qualifiedName.contentEquals(owner) && trees.getPath(m) == null && trees.getPath(t) == null &&
            Modifier.PUBLIC in m.modifiers
    }

    private fun constructor(path: TreePath, trees: Trees, owner: String): NewClassTree? {
        val t = path.leaf as? NewClassTree ?: return null
        val c = trees.getElement(path) as? ExecutableElement ?: return null
        return t.takeIf { t.arguments.size == 3 && t.classBody == null && t.enclosingExpression == null &&
            t.typeArguments.isEmpty() && binary(c,trees,owner) && c.kind == ElementKind.CONSTRUCTOR &&
            c.parameters.map { it.asType().kind } == ints }
    }

    private fun check(
        input: List<Snapshot>, sdk: Path, old: Boolean, execution: RuleExecution,
    ): Pair<Map<Path, FileResult>, Boolean> {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Range proof needs a full JDK" }
        val d = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(d, null, Charsets.UTF_8).use { mgr ->
            mgr.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(sdk))
            val byUri = input.associateBy { it.file.toUri() }
            val task = compiler.getTask(null, mgr, d, listOf("-proc:none", "--release", if (old) "8" else "17"),
                null, input.map { it.asInput() }) as JavacTask
            val units = task.parse().toList()
            task.analyze()
            val binding = Trees.instance(task)
            require(units.map { it.sourceFile.toUri() }.toSet() == byUri.keys)
            val owner = if (old) oldType else targetType
            val vecOwner = if (old) oldVec else targetVec
            val spellings = setOf("BlockPos", owner)
            val rangeNames = if(streamMode) {
                if(old) setOf("getAllInBox","betweenClosedStream") else setOf("betweenClosedStream")
            } else if (old) setOf("getAllInBoxMutable", "betweenClosed") else setOf("betweenClosed")
            val offsetNames = if (old) setOf("add", "offset") else setOf("offset")
            val result = linkedMapOf<Path, FileResult>()
            for (u in units) {
                val f = byUri.getValue(u.sourceFile.toUri())
                val matches = mutableListOf<Hit>()
                val streamAllowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val imports = mutableListOf<Edit>()
                val position = binding.sourcePositions
                var blocked = u.packageName?.toString()?.let { it == "net.minecraft" || it.startsWith("net.minecraft.") } == true
                fun span(t: Tree): IntRange? {
                    val a = position.getStartPosition(u,t)
                    val b = position.getEndPosition(u,t)
                    return if (a < 0 || b <= a || b > f.text.length) null else a.toInt() until b.toInt()
                }
                fun edit(t: Tree, pre: Set<String>, dest: String): Edit? = span(t)?.let {
                    if (f.text.substring(it) !in pre) null else Edit(it.first, it.last + 1, dest)
                }
                fun definition(path: TreePath, typeTree: Tree): List<Edit>? {
                    val c = constructor(path, binding, owner) ?: return null
                    return if (!old) emptyList() else listOf(
                        edit(c.identifier, spellings, targetType) ?: return null,
                        edit(typeTree, spellings, targetType) ?: return null
                    )
                }
                fun memberAt(p: TreePath) = binding.getElement(p) as? ExecutableElement
                fun endpoint(p: TreePath, method: MethodTree): Endpoint? {
                    constructor(p, binding, owner)?.let { c ->
                        return Endpoint(if (!old) emptyList() else listOf(edit(c.identifier, spellings, targetType) ?: return null))
                    }
                    val off = p.leaf as? MethodInvocationTree ?: return null
                    val sel = off.methodSelect as? MemberSelectTree ?: return null
                    val recv = sel.expression as? IdentifierTree ?: return null
                    val m = memberAt(p) ?: return null
                    if (sel.identifier.toString() !in offsetNames || !binary(m,binding,owner) ||
                        m.parameters.map { it.asType().kind } != ints || qn(m.returnType) != owner ||
                        Modifier.STATIC in m.modifiers || off.arguments.size != 3 || off.typeArguments.isNotEmpty()) return null
                    val v = binding.getElement(TreePath(TreePath(p,sel),recv)) as? VariableElement ?: return null
                    if (v.kind != ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in v.modifiers || qn(v.asType()) != owner) return null
                    val declPath = binding.getPath(v) ?: return null
                    if (generateSequence(declPath) { it.parentPath }.map { it.leaf }.filterIsInstance<MethodTree>().firstOrNull() !== method) return null
                    val decl = declPath.leaf as? VariableTree ?: return null
                    val rhs = decl.initializer ?: return null
                    val edits = definition(TreePath(declPath,rhs),decl.type)?.toMutableList() ?: return null
                    if (old && sel.identifier.contentEquals("add")) {
                        val r = span(sel) ?: return null
                        if (!f.text.substring(r).endsWith(".add")) return null
                        edits += Edit(r.last - 2, r.last + 1, "offset")
                    }
                    return Endpoint(edits, v, recv)
                }
                if (old) for (i in u.imports.filter { !it.isStatic && it.qualifiedIdentifier.toString() == owner }) {
                    val r = span(i)
                    if (r == null || !f.text.substring(r).matches(Regex("import[ \\t]+" + Regex.escape(owner) + "[ \\t]*;"))) blocked = true
                    else imports.add(Edit(r.first, r.last + 1,""))
                }
                object : TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t: ClassTree, x:Unit) {
                        if (t.simpleName.contentEquals("net")) blocked = true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t: VariableTree, x:Unit) {
                        if (t.name.contentEquals("net")) blocked = true
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t: TypeParameterTree, x:Unit) {
                        if (t.name.contentEquals("net")) blocked = true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t: ImportTree, x:Unit) {
                        if (!t.isStatic && t.qualifiedIdentifier.toString().substringAfterLast('.') == "net") blocked = true
                        if(streamMode && !t.isStatic && t.qualifiedIdentifier.toString()==owner) return
                        super.visitImport(t,x)
                    }
                    fun stream(p:TreePath,t:MethodInvocationTree,sel:MemberSelectTree,spelling:String,m:ExecutableElement,mark:RuleExecution.Match):Hit? {
                        val ownerName="java.util.stream.Stream"
                        val r=m.returnType as? DeclaredType ?:return null
                        if(qn(r)!=ownerName || r.typeArguments.map(::qn)!=listOf(owner) ||
                            Modifier.STATIC !in m.modifiers || m.isVarArgs || m.typeParameters.isNotEmpty() || t.typeArguments.isNotEmpty())return null
                        val spec=m.parameters.map { it.asType() }
                        val edits=mutableListOf<Edit>()
                        val allowed=mutableListOf<Tree>(sel.expression)
                        fun literal(n:ExpressionTree):Int? {
                            if(n is LiteralTree)return n.value as? Int
                            if(n is UnaryTree && n.kind==Tree.Kind.UNARY_MINUS) {
                                val positive=(n.expression as? LiteralTree)?.value as? Int ?:return null
                                return -positive
                            }
                            return null
                        }
                        val bounds=when {
                            spec.map(::qn)==listOf(owner,owner) && t.arguments.size==2 -> t.arguments.flatMap {
                                val c=constructor(TreePath(p,it),binding,owner) ?:return null
                                val values=c.arguments.map { a -> literal(a) ?:return null }
                                allowed.add(c.identifier)
                                if(old)edits.add(edit(c.identifier,spellings,targetType) ?:return null)
                                values
                            }
                            spec.size==6 && spec.all { it.kind==TypeKind.INT } && t.arguments.size==6 ->
                                t.arguments.map { literal(it) ?:return null }
                            else ->return null
                        }
                        for(i in 0..2) {
                            val order=bounds[i+3].toLong()-bounds[i].toLong()
                            if((spec.size==6 && order<0) || kotlin.math.abs(order)>31L)return null
                        }
                        fun consume(receiver:TreePath):Triple<MethodInvocationTree,TreePath,ExecutableElement>? {
                            val selected=receiver.parentPath ?:return null
                            val t1=selected.leaf as? MemberSelectTree ?:return null
                            if(t1.expression!==receiver.leaf)return null
                            val called=selected.parentPath ?:return null
                            val t2=called.leaf as? MethodInvocationTree ?:return null
                            if(t2.methodSelect!==t1 || t2.typeArguments.isNotEmpty())return null
                            val e=memberAt(called) ?:return null
                            return Triple(t2,called,e)
                        }
                        val (main,mainPath,fn)=consume(p) ?:return null
                        var form=""
                        var n=0
                        if(fn.simpleName.contentEquals("count")) {
                            if(!binary(fn,binding,ownerName) || fn.parameters.isNotEmpty() || main.arguments.isNotEmpty() ||
                                fn.returnType.kind!=TypeKind.LONG || Modifier.STATIC in fn.modifiers)return null
                            form="count"
                        } else {
                            val mapper=fn.simpleName.toString()
                            if(mapper !in setOf("mapToInt","mapToLong"))return null
                            val resultKind=if(mapper=="mapToInt")TypeKind.INT else TypeKind.LONG
                            val fnClass=if(resultKind==TypeKind.INT)"java.util.function.ToIntFunction" else "java.util.function.ToLongFunction"
                            val streamClass=if(resultKind==TypeKind.INT)"java.util.stream.IntStream" else "java.util.stream.LongStream"
                            val param=fn.parameters.singleOrNull()?.asType() as? DeclaredType ?:return null
                            if(!binary(fn,binding,ownerName) || Modifier.STATIC in fn.modifiers || qn(param)!=fnClass ||
                                qn(fn.returnType)!=streamClass || main.arguments.size!=1)return null
                            val (terminal,_,sum)=consume(mainPath) ?:return null
                            if(!binary(sum,binding,streamClass) || !sum.simpleName.contentEquals("sum") ||
                                Modifier.STATIC in sum.modifiers || sum.parameters.isNotEmpty() || terminal.arguments.isNotEmpty() ||
                                sum.returnType.kind!=resultKind)return null
                            val lambda=main.arguments.single() as? LambdaExpressionTree ?: return null
                            val lambdaPath=TreePath(mainPath,lambda)
                            val paramTree=lambda.parameters.singleOrNull() ?:return null
                            if(paramTree.type?.let { span(it)!=null }==true || !paramTree.modifiers.flags.isEmpty() ||
                                paramTree.modifiers.annotations.isNotEmpty())return null
                            paramTree.type?.let { allowed.add(it) }
                            val v=binding.getElement(TreePath(lambdaPath,paramTree)) as? VariableElement ?:return null
                            if(v.kind!=ElementKind.PARAMETER || qn(v.asType())!=owner)return null
                            if(lambda.bodyKind!=LambdaExpressionTree.BodyKind.EXPRESSION)return null
                            fun expression(x:TreePath,depth:Int=0):Boolean {
                                if(depth>32)return false
                                return when(val leaf=x.leaf) {
                                    is ParenthesizedTree -> expression(TreePath(x,leaf.expression),depth+1)
                                    is BinaryTree -> leaf.kind in setOf(Tree.Kind.PLUS,Tree.Kind.MINUS,Tree.Kind.MULTIPLY) &&
                                        expression(TreePath(x,leaf.leftOperand),depth+1) && expression(TreePath(x,leaf.rightOperand),depth+1)
                                    is LiteralTree -> leaf.value is Int || leaf.value is Long
                                    is MethodInvocationTree -> {
                                        val ms=leaf.methodSelect as? MemberSelectTree ?:return false
                                        val method=memberAt(x) ?:return false
                                        val q=TreePath(TreePath(x,ms),ms.expression)
                                        if(q.leaf !is IdentifierTree || binding.getElement(q)!=v ||
                                            method.simpleName.toString() !in coordinateNames || !binary(method,binding,vecOwner) ||
                                            Modifier.STATIC in method.modifiers || method.parameters.isNotEmpty() ||
                                            method.returnType.kind!=TypeKind.INT || leaf.typeArguments.isNotEmpty() || leaf.arguments.isNotEmpty())false
                                        else { n++;true }
                                    }
                                    else -> false
                                }
                            }
                            if(!expression(TreePath(lambdaPath,lambda.body)) || n==0)return null
                            form=mapper
                        }
                        if(old)edits.add(edit(sel,spellings.map { it+"."+spelling }.toSet(),targetType+".betweenClosedStream") ?:return null)
                        streamAllowed.addAll(allowed)
                        return Hit(mark,changed=edits,reads=n,streamShape=spec.size.toString()+":"+bounds.joinToString(",")+":"+form)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        if(streamMode) {
                            val bindingType=binding.getElement(currentPath) as? TypeElement
                            if(bindingType?.qualifiedName?.contentEquals(owner)==true && t !in streamAllowed)blocked=true
                        }
                        super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        if(streamMode) {
                            val bindingType=binding.getElement(currentPath) as? TypeElement
                            if(bindingType?.qualifiedName?.contentEquals(owner)==true && t !in streamAllowed)blocked=true
                        }
                        super.visitMemberSelect(t,x)
                    }
                    override fun visitMethodInvocation(t: MethodInvocationTree, x: Unit) {
                        val p = currentPath
                        val selector = t.methodSelect as? MemberSelectTree
                        val spelling = selector?.identifier?.toString() ?: (t.methodSelect as? IdentifierTree)?.name?.toString()
                        val m = memberAt(p)
                        val exact = binary(m,binding,owner)
                        if (spelling in rangeNames && (exact || selector?.expression?.toString() in spellings ||
                            (old && selector?.expression?.toString() == "BlockPos.Mutable"))) {
                            val mark = execution.match(active,f.file,u.lineMap.getLineNumber(
                                position.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                            fun admitted(): Hit? {
                                if(streamMode) {
                                    if(m==null || !exact || selector==null || spelling==null)return null
                                    val qualifier=binding.getElement(TreePath(TreePath(p,selector),selector.expression)) as? TypeElement ?:return null
                                    if(!qualifier.qualifiedName.contentEquals(owner) || binding.getPath(qualifier)!=null)return null
                                    return stream(p,t,selector,spelling,m,mark)
                                }
                                if (m == null || !exact || Modifier.STATIC !in m.modifiers || m.typeParameters.isNotEmpty() ||
                                    m.parameters.map { qn(it.asType()) } != listOf(owner,owner) || t.arguments.size != 2 ||
                                    t.typeArguments.isNotEmpty() || selector == null) return null
                                val returnType = m.returnType as? DeclaredType ?: return null
                                if (qn(returnType) != "java.lang.Iterable" || returnType.typeArguments.map(::qn) != listOf(owner)) return null
                                val type = binding.getElement(TreePath(TreePath(p,selector),selector.expression)) as? TypeElement ?: return null
                                if (!type.qualifiedName.contentEquals(owner) || binding.getPath(type) != null) return null
                                val loopPath = p.parentPath ?: return null
                                val loop = loopPath.leaf as? EnhancedForLoopTree ?: return null
                                if (loop.expression !== t) return null
                                val cursor = binding.getElement(TreePath(loopPath,loop.variable)) as? VariableElement ?: return null
                                if (cursor.kind != ElementKind.LOCAL_VARIABLE || qn(cursor.asType()) != owner) return null
                                val method = generateSequence(loopPath) { it.parentPath }.map { it.leaf }.filterIsInstance<MethodTree>().firstOrNull()
                                    ?: return null
                                val limits=t.arguments.map { endpoint(TreePath(p,it),method) ?: return null }
                                val altered = if (!old) emptyList() else listOf(
                                    edit(loop.variable.type,spellings,targetType) ?: return null,
                                    edit(selector,spellings.map { it+"."+spelling }.toSet(),targetType+".betweenClosed") ?: return null
                                ) + limits.flatMap { it.changed }
                                return Hit(mark,cursor,loop,altered,limits)
                            }
                            matches.add(admitted() ?: Hit(mark))
                        }
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                val cursors = matches.mapNotNull { h -> h.cursor?.let { it to h } }.toMap()
                val origins = matches.flatMap { it.endpoints }.mapNotNull { it.origin }.toSet()
                val admittedOriginUses = matches.flatMap { it.endpoints }.mapNotNull { it.use }.toSet()
                if (cursors.isNotEmpty()) {
                    object : TreePathScanner<Unit,Unit>() {
                        override fun visitIdentifier(t: IdentifierTree,x:Unit) {
                            val p = currentPath
                            val variable = binding.getElement(p)
                            if (variable in origins && t !in admittedOriginUses) blocked = true
                            val hit=cursors[variable]
                            if (hit != null) {
                                val s=p.parentPath?.leaf as? MemberSelectTree
                                val g=p.parentPath?.parentPath
                                val call=g?.leaf as? MethodInvocationTree
                                val fn=g?.let(::memberAt)
                                val lineage=generateSequence(p) { it.parentPath }.map { it.leaf }.takeWhile { it !== hit.loop }.toList()
                                val suspended=lineage.any { it is LambdaExpressionTree || it is ClassTree || it is MethodTree }
                                if (s?.expression !== t || call?.methodSelect !== s || call.arguments.isNotEmpty() ||
                                    call.typeArguments.isNotEmpty() || fn == null || fn.simpleName.toString() !in coordinateNames ||
                                    fn.parameters.isNotEmpty() || fn.returnType.kind != TypeKind.INT ||
                                    Modifier.STATIC in fn.modifiers || !binary(fn,binding,vecOwner) || suspended) hit.escaped=true
                                else hit.reads++
                            }
                            super.visitIdentifier(t,x)
                        }
                    }.scan(u,Unit)
                }
                result[f.file]=FileResult(matches,imports,blocked)
            }
            return result to d.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production block range source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production block range source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Block range cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }


    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==active) { "Expected range profile and two independently pinned stock SDKs" }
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
            if (!oldValid || a.values.any { it.blocked } || hits.any { if(streamMode)it.streamShape==null else it.cursor==null || it.escaped || it.reads==0 })
                return held(if(streamMode)"BlockPos stream must have bounded literal native endpoints and a direct count or closed native primitive sum; cursor/stream escape and world callbacks are held" else "Range must be a direct enhanced-for over exact fresh endpoints or closed final local integer offsets, with only native cursor-coordinate reads")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.changed })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping range source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> if(streamMode)r.streamShape==null else r.cursor==null || r.escaped } } ||
                a.any { (p,u) -> u.hits.map { h -> Triple(h.reads,h.endpoints.map { it.origin!=null },h.streamShape) } !=
                    b.getValue(p).hits.map { h -> Triple(h.reads,h.endpoints.map { it.origin!=null },h.streamShape) } })
                return held("Exact target range, endpoint binding or closed loop consumer is unproven; no source was rewritten")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Range input drift after proof"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(streamMode)"Remap bounded native BlockPos stream without replacing its traversal or mutable cursor" else "Remap typed inclusive mutable BlockPos traversal",it.before,it.after,Confidence.HIGH,active)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed block range proof failed"))
        }
    }

    companion object {
        const val streamProfile="forge-native-java-blockpos-stream-v1"
        const val profile="forge-native-java-blockpos-range-v1"
        private const val oldType="net.minecraft.util.math.BlockPos"
        private const val targetType="net.minecraft.core.BlockPos"
        private const val oldVec="net.minecraft.util.math.vector.Vector3i"
        private const val targetVec="net.minecraft.core.Vec3i"
        private val ints=List(3) { TypeKind.INT }
        private val coordinateNames=setOf("getX","getY","getZ")
    }
}
