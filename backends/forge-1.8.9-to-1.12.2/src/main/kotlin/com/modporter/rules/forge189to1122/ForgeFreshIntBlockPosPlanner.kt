package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.tools.*

/** Relocate a proven fresh immutable integer coordinate without changing evaluation or lifetime. */
internal object ForgeFreshIntBlockPosPlanner {
    private const val old = "net.minecraft.util.BlockPos"
    private const val target = "net.minecraft.util.math.BlockPos"
    private val axes = setOf("getX", "getY", "getZ")
    private const val facing = "net.minecraft.util.EnumFacing"
    private const val entity = "net.minecraft.entity.Entity"
    private val threeInts = listOf("int", "int", "int")
    private data class Edit(val start: Int, val end: Int)
    private data class Graph(val trace: List<String>, val edits: List<Edit>)

    fun prepare(path: Path, before: String, oldSdk: Path, targetSdk: Path, directional: Boolean = false, floating: Boolean = false, entitySnapshot: Boolean = false): String {
        require("\\u" !in before) { "Escaped Java is not supported by the exact integer coordinate profile" }
        val plan = try {
            analyze(path, before, oldSdk, "old") { closed(it, before, old, directional, floating, entitySnapshot) }
        } catch (oldFailure: AttributionFailure) {
            // A target-valid closed or unrelated file is a no-op, never authorization to edit failed old source.
            try {
                analyze(path, before, targetSdk, "target") { closed(it, before, target, directional, floating, entitySnapshot) }
            } catch (newFailure: AttributionFailure) {
                throw oldFailure
            }
            return before
        }
        if (plan.trace.none { it == allocationTrace(floating, entitySnapshot) }) return before
        require(plan.edits.isNotEmpty()) { "No exact source positions for the native coordinate type" }
        val after = StringBuilder(before).apply {
            plan.edits.sortedByDescending(Edit::start).forEach { replace(it.start, it.end, target) }
        }.toString()
        val staged = analyze(path, after, targetSdk, "target") { closed(it, after, target, directional, floating, entitySnapshot) }
        require(staged.trace == plan.trace && staged.edits.size == plan.edits.size) {
            "Staged target coordinate owner, descriptor or closure differs from the old attributed graph"
        }
        return after
    }

    private fun allocationTrace(floating: Boolean, entitySnapshot: Boolean) =
        when {
            entitySnapshot -> "allocation:(Entity)"
            floating -> "allocation:(DDD)"
            else -> "allocation:(III)"
        }

    private class AttributionFailure(message: String) : IllegalArgumentException(message)
    private data class Scope(val unit: CompilationUnitTree, val trees: Trees)
    private fun <R> analyze(file: Path, text: String, sdk: Path, side: String, block: (Scope) -> R): R {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for BlockPos attribution" }
        val diag = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diag, null, Charsets.UTF_8).use { f ->
            f.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            f.setLocationFromPaths(StandardLocation.CLASS_PATH, listOf(sdk))
            val src = object : SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignore: Boolean): CharSequence = text
            }
            val task = compiler.getTask(null, f, diag, listOf("-proc:none", "-source", "8", "-target", "8"),
                null, listOf(src)) as JavacTask
            val unit = task.parse().single()
            val pkg = unit.packageName?.toString().orEmpty()
            require(pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.") &&
                pkg != "net.minecraftforge" && !pkg.startsWith("net.minecraftforge.")) {
                "Authored stock namespace conflicts with BlockPos ownership"
            }
            task.analyze()
            val errors = diag.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            if (errors.isNotEmpty()) throw AttributionFailure(
                "$side javac attribution rejected the complete BlockPos source (first error at line " + errors.first().lineNumber + ")"
            )
            block(Scope(unit, Trees.instance(task)))
        }
    }




    private fun Scope.binary(e: Element?, expected: String): Boolean {
        val type = e as? TypeElement ?: return false
        return type.qualifiedName.contentEquals(expected) && trees.getPath(type) == null
    }

    private fun closed(scope: Scope, source: String, fqn: String, directional: Boolean, floating: Boolean, entitySnapshot: Boolean): Graph = with(scope) {
        val vec = fqn.substringBeforeLast('.') + ".Vec3i"
        val locals = IdentityHashMap<VariableElement, Tree>()
        val initializers = Collections.newSetFromMap(IdentityHashMap<NewClassTree, Boolean>())
        val allowedTypes = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
        val edits = linkedSetOf<Edit>()
        val trace = mutableListOf<String>()

        fun absoluteType(node: Tree) {
            if (node is IdentifierTree) {
                require(node.name.contentEquals("BlockPos")) { "Unexpected coordinate type syntax" }
                return
            }
            val start = trees.sourcePositions.getStartPosition(unit, node).toInt()
            val end = trees.sourcePositions.getEndPosition(unit, node).toInt()
            require(start >= 0 && end in (start + 1)..source.length && source.substring(start, end) == fqn) {
                "Expected an exact qualified coordinate type token"
            }
            edits.add(Edit(start, end))
        }

        fun primitiveTrace(m: ExecutableElement?): String? {
            if (m == null || Modifier.STATIC in m.modifiers) return null
            if (m.simpleName.toString() in axes && binary(m.enclosingElement, vec) &&
                m.parameters.isEmpty() && m.returnType.toString() == "int") return "read:" + m.simpleName
            if (!floating && !entitySnapshot && m.simpleName.contentEquals("add") && binary(m.enclosingElement, fqn) &&
                m.parameters.map { it.asType().toString() } == threeInts && m.returnType.toString() == fqn)
                return "offset:(III)"
            if (directional && binary(m.enclosingElement, fqn) && m.returnType.toString() == fqn &&
                m.modifiers == setOf(Modifier.PUBLIC)) {
                val args = m.parameters.map { it.asType().toString() }
                val name = m.simpleName.toString()
                if (name == "offset" && args == listOf(facing, "int")) return "direction:offset:(Facing,I)"
                if (name in setOf("up", "down") && args in listOf(emptyList(),listOf("int")))
                    return "direction:$name:$args"
            }
            return null
        }

        fun coordinateResult(shape: String?) = shape == "offset:(III)" || shape?.startsWith("direction:") == true

        fun executionFence(path: TreePath): Tree = generateSequence(path) { it.parentPath }
            .map(TreePath::getLeaf)
            .first { it is MethodTree || it is LambdaExpressionTree || it is ClassTree }

        fun freshReceiver(path: TreePath): Boolean {
            return when (val n = path.leaf) {
                is IdentifierTree -> (trees.getElement(path) as? VariableElement)?.let(locals::containsKey) == true
                is MethodInvocationTree -> {
                    val m = trees.getElement(path) as? ExecutableElement
                    val select = n.methodSelect as? MemberSelectTree
                    coordinateResult(primitiveTrace(m)) && select != null &&
                        freshReceiver(TreePath(TreePath(path, select), select.expression))
                }
                else -> false
            }
        }

        fun feedsPrimitive(path: TreePath): Boolean {
            val selectPath = path.parentPath ?: return false
            val select = selectPath.leaf as? MemberSelectTree ?: return false
            if (select.expression !== path.leaf) return false
            val use = selectPath.parentPath ?: return false
            val call = use.leaf as? MethodInvocationTree ?: return false
            return call.methodSelect === select && primitiveTrace(trees.getElement(use) as? ExecutableElement) != null
        }

        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val name = node.qualifiedIdentifier.toString()
                if (name == fqn && !node.isStatic) {
                    require(binary(trees.getElement(TreePath(currentPath, node.qualifiedIdentifier)), fqn)) {
                        "Coordinate import does not bind to the native SDK type"
                    }
                    absoluteType(node.qualifiedIdentifier)
                    return
                }
                require(!(node.isStatic && name.startsWith(fqn + ".")) &&
                    name != fqn.substringBeforeLast('.') + ".*") {
                    "Coordinate namespace wildcards and static imports are outside the exact closure"
                }
                super.visitImport(node, ignored)
            }

            override fun visitVariable(node: VariableTree, ignored: Unit?) {
                val variable = trees.getElement(currentPath) as? VariableElement
                val type = node.type
                if (variable != null && type != null && binary(trees.getElement(TreePath(currentPath, type)), fqn)) {
                    val allocation = node.initializer as? NewClassTree
                    require(variable.kind == ElementKind.LOCAL_VARIABLE && Modifier.FINAL in variable.modifiers &&
                        allocation != null && allocation.classBody == null && allocation.enclosingExpression == null) {
                        "Native coordinates must be fresh final locals; fields, parameters, and open values are held"
                    }
                    val a = TreePath(currentPath, allocation)
                    val ctor = trees.getElement(a) as? ExecutableElement
                    require(ctor?.kind == ElementKind.CONSTRUCTOR && binary(ctor.enclosingElement, fqn) &&
                        ctor.parameters.map { it.asType().toString() } == (when {
                            entitySnapshot -> listOf(entity)
                            floating -> List(3) { "double" }
                            else -> threeInts
                        }) &&
                        (!entitySnapshot || binary((ctor.parameters.single().asType() as? javax.lang.model.type.DeclaredType)?.asElement(), entity)) &&
                        (!floating || allocation.arguments.all { trees.getTypeMirror(TreePath(a, it)).kind ==
                            javax.lang.model.type.TypeKind.DOUBLE }) &&
                        binary(trees.getElement(TreePath(a, allocation.identifier)), fqn)) {
                        if (entitySnapshot) "Expected the exact stock Entity coordinate snapshot constructor" else
                            if (floating) "The native double coordinate requires three exact double argument expressions" else
                            "Only the exact native three-int coordinate constructor is supported"
                    }
                    locals[variable] = executionFence(currentPath)
                    initializers.add(allocation)
                    allowedTypes.add(type)
                    allowedTypes.add(allocation.identifier)
                }
                super.visitVariable(node, ignored)
            }

            override fun visitNewClass(node: NewClassTree, ignored: Unit?) {
                if (binary(trees.getElement(TreePath(currentPath, node.identifier)), fqn)) {
                    require(node in initializers) { "Unbound or escaping native coordinate allocation is held" }
                    trace.add(allocationTrace(floating, entitySnapshot))
                }
                super.visitNewClass(node, ignored)
            }

            override fun visitMethodInvocation(node: MethodInvocationTree, ignored: Unit?) {
                val select = node.methodSelect as? MemberSelectTree
                if (select != null && freshReceiver(TreePath(TreePath(currentPath, select), select.expression))) {
                    val shape = primitiveTrace(trees.getElement(currentPath) as? ExecutableElement)
                    require(shape != null) { "Only exact native getter or integer offset calls are supported on these fresh coordinates" }
                    require(!coordinateResult(shape) || feedsPrimitive(currentPath)) {
                        "An integer offset coordinate may only be consumed inside the verified native read/offset chain"
                    }
                    if (shape.startsWith("direction:")) {
                        val values=node.arguments.map { trees.getTypeMirror(TreePath(currentPath,it)) }
                        require(if(shape.startsWith("direction:offset:"))
                            values.size==2 && (values[0].toString()==facing ||
                                values[0].kind==javax.lang.model.type.TypeKind.NULL) && values[1].toString()=="int"
                        else values.all { it.toString()=="int" }) {
                            "Directional coordinates require exact EnumFacing (or null) and already-int arguments"
                        }
                    }
                    trace.add(shape)
                }
                super.visitMethodInvocation(node, ignored)
            }

            override fun visitIdentifier(node: IdentifierTree, ignored: Unit?) {
                val bound = trees.getElement(currentPath)
                if (binary(bound, fqn)) {
                    require(node in allowedTypes) { "Unexpected native coordinate type use beyond a verified fresh allocation" }
                    absoluteType(node)
                }
                if (bound is VariableElement && locals.containsKey(bound)) {
                    require(locals[bound] === executionFence(currentPath)) {
                        "A native coordinate cannot be captured across a lambda or nested executable boundary"
                    }
                    require(feedsPrimitive(currentPath)) { "Coordinate local escapes the verified primitive read/offset chain" }
                }
                super.visitIdentifier(node, ignored)
            }

            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                if (binary(trees.getElement(currentPath), fqn)) {
                    require(node in allowedTypes) { "Unexpected native coordinate type use beyond a verified fresh allocation" }
                    absoluteType(node)
                }
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        Graph(trace, edits.toList())
    }
}
