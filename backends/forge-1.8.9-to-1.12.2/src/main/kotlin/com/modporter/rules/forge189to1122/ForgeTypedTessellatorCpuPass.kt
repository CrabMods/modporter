package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.BlockTree
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.tree.TypeCastTree
import com.sun.source.tree.UnaryTree
import com.sun.source.tree.VariableTree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind

/** Closed CPU-only batch: no uploader, protocol replacement, or change to an open virtual call. */
internal object ForgeTypedTessellatorCpu {
    private const val tess = "net.minecraft.client.renderer.Tessellator"
    private const val oldBuffer = "net.minecraft.client.renderer.WorldRenderer"
    private const val targetBuffer = "net.minecraft.client.renderer.BufferBuilder"
    private const val formats = "net.minecraft.client.renderer.vertex.DefaultVertexFormats"
    private const val vertexFormat = "net.minecraft.client.renderer.vertex.VertexFormat"
    private const val vertexElement = "net.minecraft.client.renderer.vertex.VertexFormatElement"
    private val numeric = setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
    private val arithmetic = setOf(Tree.Kind.PLUS,Tree.Kind.MINUS,Tree.Kind.MULTIPLY,Tree.Kind.DIVIDE,Tree.Kind.REMAINDER,
        Tree.Kind.LEFT_SHIFT,Tree.Kind.RIGHT_SHIFT,Tree.Kind.UNSIGNED_RIGHT_SHIFT,Tree.Kind.AND,Tree.Kind.OR,Tree.Kind.XOR)
    private const val legacyGetter = "getWorldRenderer"
    private const val targetGetter = "getBuffer"
    private enum class Stage { BEGIN_TEX, BEGIN_TINT, VERTEX_TEX, VERTEX_TINT, FINISH }
    private data class Spec(val name: String, val params: List<String>, val output: String)
    private data class Call(val start: Int, val end: Int, val line: Int, val stage: Stage)
    private data class Entry(val call: Call, val index: Int, val originIndex: Int, val node: Tree)

    fun prepare(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, newSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact CPU tessellator profile" }
        val old = try {
            planner.analyze(sources, listOf(oldSdk), "old") { graph ->
                graph.associate { it.file to classify(it, sources.getValue(it.file), false) }
            }.filterValues { it.isNotEmpty() }
        } catch (oldFailure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources, listOf(newSdk), "target") { } }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw oldFailure }
            return emptyList()
        }
        if (old.isEmpty()) return emptyList()
        require(!writing || old.size == 1) { "CPU tessellator writes at most one edited Java file" }
        val staged = sources.toMutableMap()
        val expected = mutableMapOf<Path, Map<Int, Stage>>()
        val results = old.map { (file, calls) ->
            val ordered = calls.sortedBy(Call::start)
            require(ordered.zipWithNext().none { (a,b) -> a.end > b.start }) { "Overlapping CPU tessellator receiver edits" }
            val delta = targetGetter.length - legacyGetter.length
            expected[file] = ordered.mapIndexed { i, call -> call.start + i * delta to call.stage }.toMap()
            val after = StringBuilder(sources.getValue(file)).apply {
                ordered.asReversed().forEach { replace(it.end - legacyGetter.length, it.end, targetGetter) }
            }.toString()
            staged[file] = after
            ForgeTypedRegistryFieldPlanner.Prepared(file, after, ordered.map(Call::line))
        }
        planner.analyze(staged, listOf(newSdk), "target") { graph ->
            graph.forEach { scope ->
                val actual = classify(scope, staged.getValue(scope.file), true).associate { it.start to it.stage }
                require(actual == expected[scope.file].orEmpty()) { "Staged CPU tessellator batch no longer matches its exact native proof" }
            }
        }
        return results
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.stock(symbol: Element?, name: String): Boolean =
        symbol is TypeElement && symbol.qualifiedName.contentEquals(name) && trees.getPath(symbol) == null

    private fun ForgeTypedRegistryFieldPlanner.Scope.method(p: TreePath, owner: String, spec: Spec): Boolean {
        val e = trees.getElement(p) as? ExecutableElement ?: return false
        return e.kind == ElementKind.METHOD && stock(e.enclosingElement, owner) && e.simpleName.contentEquals(spec.name) &&
            Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers && !e.isVarArgs && e.typeParameters.isEmpty() &&
            e.parameters.map { it.asType().toString() } == spec.params && e.returnType.toString() == spec.output
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.range(node: Tree, text: String): IntRange {
        val start = trees.sourcePositions.getStartPosition(unit, node).toInt()
        val end = trees.sourcePositions.getEndPosition(unit, node).toInt()
        require(start >= 0 && end in (start + 1)..text.length) { "Cannot locate exact CPU tessellator source range" }
        return start until end
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.hold(node: Tree, text: String, message: String): Nothing {
        val line = unit.lineMap.getLineNumber(range(node, text).first.toLong())
        throw ForgeTypedRegistryFieldPlanner.HeldField(file, line.toInt(), message)
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.pureNumeric(path: TreePath): Boolean {
        if (trees.getTypeMirror(path)?.kind !in numeric) return false
        return when (val t = path.leaf) {
            is LiteralTree -> true
            is IdentifierTree -> (trees.getElement(path) as? VariableElement)?.kind in
                setOf(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER)
            is ParenthesizedTree -> pureNumeric(TreePath(path,t.expression))
            is TypeCastTree -> pureNumeric(TreePath(path,t.expression))
            is BinaryTree -> t.kind in arithmetic && pureNumeric(TreePath(path,t.leftOperand)) &&
                pureNumeric(TreePath(path,t.rightOperand))
            is UnaryTree -> t.kind in setOf(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS,Tree.Kind.BITWISE_COMPLEMENT) &&
                pureNumeric(TreePath(path,t.expression))
            else -> false
        }
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.freshFormat(path: TreePath, text: String): Stage {
        val expectedAdd = Spec("addElement", listOf(vertexElement), vertexFormat)
        var cursor = path
        val reversed = mutableListOf<String>()
        while (cursor.leaf is MethodInvocationTree) {
            val call = cursor.leaf as MethodInvocationTree
            val selector = call.methodSelect as? MemberSelectTree
                ?: hold(call,text,"CPU tessellator requires a fresh stock vertex layout")
            val arg = call.arguments.singleOrNull() as? MemberSelectTree
                ?: hold(call,text,"CPU tessellator requires ordered immutable stock vertex elements")
            val fieldPath = TreePath(cursor,arg)
            val field = trees.getElement(fieldPath) as? VariableElement
            if (!method(cursor,vertexFormat,expectedAdd) || call.typeArguments.isNotEmpty() || field == null ||
                field.kind != ElementKind.FIELD || !stock(field.enclosingElement,formats) ||
                !stock(trees.getElement(TreePath(fieldPath,arg.expression)),formats) ||
                field.asType().toString() != vertexElement ||
                field.modifiers != setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                hold(call,text,"CPU tessellator requires ordered immutable stock vertex elements")
            reversed.add(field.simpleName.toString())
            cursor = TreePath(TreePath(cursor,selector),selector.expression)
        }
        val create = cursor.leaf as? NewClassTree
            ?: hold(path.leaf,text,"CPU tessellator requires a fresh stock vertex layout; shared VertexFormat is mutable")
        val ctor = trees.getElement(cursor) as? ExecutableElement
        if (ctor == null || ctor.kind != ElementKind.CONSTRUCTOR || !stock(ctor.enclosingElement,vertexFormat) ||
            Modifier.PUBLIC !in ctor.modifiers || ctor.parameters.isNotEmpty() || create.arguments.isNotEmpty() ||
            create.classBody != null || create.enclosingExpression != null || create.typeArguments.isNotEmpty())
            hold(create,text,"CPU tessellator requires an exact fresh zero-argument VertexFormat")
        return when (reversed.asReversed()) {
            listOf("POSITION_3F","TEX_2F") -> Stage.BEGIN_TEX
            listOf("POSITION_3F","TEX_2F","COLOR_4UB") -> Stage.BEGIN_TINT
            else -> hold(path.leaf,text,"CPU tessellator vertex format is outside the two exact stock layouts")
        }
    }

    private fun classify(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, staged: Boolean): List<Call> = with(scope) {
        val b = if (staged) targetBuffer else oldBuffer
        val name = if (staged) targetGetter else legacyGetter
        val groups = linkedMapOf<VariableElement, MutableList<Entry>>()
        val allowedIdentifiers = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
        val begin = Spec("begin", listOf("int", vertexFormat), "void")
        val pos = Spec("pos", List(3) { "double" }, b)
        val tex = Spec("tex", List(2) { "double" }, b)
        val color = Spec("color", List(4) { "int" }, b)
        val end = Spec("endVertex", emptyList(), "void")
        val finish = Spec("finishDrawing", emptyList(), "void")
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethodInvocation(node: MethodInvocationTree, ignored: Unit?) {
                val symbol = trees.getElement(currentPath) as? ExecutableElement
                if (symbol != null && symbol.simpleName.contentEquals(name) && stock(symbol.enclosingElement, tess)) {
                    inspect(node, currentPath)
                }
                super.visitMethodInvocation(node, ignored)
            }

            private fun inspect(node: MethodInvocationTree, path: TreePath) {
                if (!method(path, tess, Spec(name, emptyList(), b)) || node.typeArguments.isNotEmpty())
                    hold(node, text, "Unexpected native tessellator getter descriptor")
                val get = node.methodSelect as? MemberSelectTree
                    ?: hold(node, text, "CPU tessellator getter needs an explicit fresh final local receiver")
                val receiver = get.expression as? IdentifierTree
                    ?: hold(node, text, "CPU tessellator receiver must be a fresh final local, not an open or singleton receiver")
                val variable = trees.getElement(TreePath(TreePath(path, get), receiver)) as? VariableElement
                    ?: hold(node, text, "CPU tessellator receiver must be a fresh final local")
                if (variable.kind != ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in variable.modifiers ||
                    variable.asType().toString() != tess)
                    hold(node, text, "CPU tessellator receiver must be an exact fresh final local; open receivers are held")
                val declarationPath = trees.getPath(variable)
                    ?: hold(node, text, "CPU tessellator local declaration is absent")
                val declaration = declarationPath.leaf as? VariableTree
                    ?: hold(node, text, "CPU tessellator local declaration is absent")
                val create = declaration.initializer as? NewClassTree
                    ?: hold(node, text, "CPU tessellator receiver requires a direct native allocation")
                val constructor = trees.getElement(TreePath(declarationPath, create)) as? ExecutableElement
                val capacity = (create.arguments.singleOrNull() as? LiteralTree)?.value as? Int
                if (constructor == null || constructor.kind != ElementKind.CONSTRUCTOR || !stock(constructor.enclosingElement, tess) ||
                    Modifier.PUBLIC !in constructor.modifiers || constructor.parameters.map { it.asType().toString() } != listOf("int") ||
                    create.classBody != null || create.enclosingExpression != null || create.typeArguments.isNotEmpty() ||
                    capacity == null || capacity !in 64..262_144)
                    hold(create, text, "CPU tessellator requires exact stock constructor and literal int capacity from 64 to 262144")
                val block = declarationPath.parentPath?.leaf as? BlockTree
                    ?: hold(node, text, "CPU tessellator requires a direct enclosing batch block")

                val chain = mutableListOf<TreePath>()
                var last = path
                while (true) {
                    val select = last.parentPath ?: break
                    val sel = select.leaf as? MemberSelectTree ?: break
                    val invoke = select.parentPath ?: break
                    val invocation = invoke.leaf as? MethodInvocationTree ?: break
                    if (sel.expression !== last.leaf || invocation.methodSelect !== sel) break
                    if (invocation.typeArguments.isNotEmpty()) hold(invocation, text, "Explicit arguments on CPU buffer calls are held")
                    chain.add(invoke)
                    last = invoke
                }
                val stmt = last.parentPath?.leaf as? ExpressionStatementTree
                    ?: hold(node, text, "CPU buffer must end in a native void statement and never escape")
                if (stmt.expression !== last.leaf || last.parentPath.parentPath?.leaf !== block)
                    hold(node, text, "CPU tessellator batch must be contiguous in the same block")
                fun shape(vararg wanted: Spec): Boolean =
                    chain.size == wanted.size && chain.indices.all { method(chain[it], b, wanted[it]) }
                val stage = when {
                    shape(begin) -> {
                        val start = chain.single().leaf as MethodInvocationTree
                        val mode = (start.arguments[0] as? LiteralTree)?.value
                        if (mode != 7) hold(start,text,"CPU tessellator requires literal primitive mode 7")
                        freshFormat(TreePath(chain.single(),start.arguments[1]),text)
                    }
                    shape(pos,tex,end) || shape(pos,tex,color,end) -> {
                        if (chain.dropLast(1).any { invocation ->
                                (invocation.leaf as MethodInvocationTree).arguments.any { !pureNumeric(TreePath(invocation,it)) }
                            }) hold(node,text,"CPU tessellator vertex operands must be closed primitive arithmetic")
                        if (chain.size == 3) Stage.VERTEX_TEX else Stage.VERTEX_TINT
                    }
                    shape(finish) -> Stage.FINISH
                    else -> hold(node, text, "CPU buffer operation is outside the exact begin, vertex, and finish batch")
                }
                val qualified = range(get, text)
                val stop = qualified.last + 1
                if (text.substring(stop - name.length, stop) != name) hold(node, text, "Cannot locate exact CPU tessellator getter token")
                val start = range(node, text).first
                val call = Call(start, stop, unit.lineMap.getLineNumber(start.toLong()).toInt(), stage)
                val i = block.statements.indexOfFirst { it === stmt }
                val origin = block.statements.indexOfFirst { it === declaration }
                if (origin < 0 || i <= origin) hold(stmt, text, "CPU tessellator batch must follow its own local declaration")
                allowedIdentifiers.add(receiver)
                groups.getOrPut(variable) { mutableListOf() }.add(Entry(call, i, origin, node))
            }
        }.scan(unit, null)
        if (groups.isEmpty()) return emptyList()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(node: IdentifierTree, ignored: Unit?) {
                if (trees.getElement(currentPath) in groups.keys && node !in allowedIdentifiers)
                    hold(node, text, "Fresh CPU tessellator also escapes or reaches an unverified uploader or consumer")
                super.visitIdentifier(node, ignored)
            }
        }.scan(unit, null)
        return groups.values.flatMap { batch ->
            val sorted = batch.sortedBy(Entry::index)
            val first = sorted.first()
            val stages = sorted.map { it.call.stage }
            val vertex = if (stages.first() == Stage.BEGIN_TEX) Stage.VERTEX_TEX else Stage.VERTEX_TINT
            if (sorted.size !in 3..6 ||
                sorted.indices.any { sorted[it].originIndex != first.originIndex || sorted[it].index != first.originIndex + it + 1 } ||
                stages.first() !in setOf(Stage.BEGIN_TEX, Stage.BEGIN_TINT) ||
                stages.last() != Stage.FINISH || stages.drop(1).dropLast(1).any { it != vertex })
                hold(first.node, text, "Expected one contiguous stock begin, one to four matching CPU vertices, and finish")
            sorted.map(Entry::call)
        }
    }
}

internal class ForgeTypedTessellatorCpuPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, clientPin, explicitPlanner = ForgeTypedTessellatorCpu::prepare) {
    companion object {
        const val profile = "forge1122-typed-tessellator-cpu-batch-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.client.renderer.Tessellator", "", emptyList())
    }
}
