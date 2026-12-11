package com.modporter.rules.forge189to1122

import com.sun.source.tree.ExpressionTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror

/** Both native sqrt overloads preserve bits only when their descriptor is preserved. */
internal object ForgeTypedStockSqrt {
    private const val oldOwner = "net.minecraft.util.MathHelper"
    private const val newOwner = "net.minecraft.util.math.MathHelper"
    private data class Symbol(val target: String, val kinds: List<TypeKind>, val result: TypeKind = TypeKind.FLOAT, val randomFirst: Boolean = false)
    private val roots = mapOf("sqrt_float" to Symbol("sqrt", listOf(TypeKind.FLOAT)), "sqrt_double" to Symbol("sqrt", listOf(TypeKind.DOUBLE)))
    private val trigonometric = roots + mapOf("sin" to Symbol("sin", listOf(TypeKind.FLOAT)), "cos" to Symbol("cos", listOf(TypeKind.FLOAT)))
    private val intClamp = mapOf("clamp_int" to Symbol("clamp", List(3) { TypeKind.INT }, TypeKind.INT))
    private val absoluteAndTrigonometry = trigonometric + mapOf(
        "abs" to Symbol("abs", listOf(TypeKind.FLOAT)),
        "abs_int" to Symbol("abs", listOf(TypeKind.INT), TypeKind.INT),
    )
    private val clamped = roots + mapOf("clamp_float" to Symbol("clamp", List(3) { TypeKind.FLOAT }))
    private val rounded = mapOf(
        "floor_float" to Symbol("floor", listOf(TypeKind.FLOAT), TypeKind.INT),
        "floor_double" to Symbol("floor", listOf(TypeKind.DOUBLE), TypeKind.INT),
        "ceiling_float_int" to Symbol("ceil", listOf(TypeKind.FLOAT), TypeKind.INT),
        "ceiling_double_int" to Symbol("ceil", listOf(TypeKind.DOUBLE), TypeKind.INT),
    )
    private val angularAndRandom = mapOf(
        "wrapAngleTo180_float" to Symbol("wrapDegrees", listOf(TypeKind.FLOAT)),
        "getRandomIntegerInRange" to Symbol("getInt", listOf(TypeKind.DECLARED, TypeKind.INT, TypeKind.INT),
            TypeKind.INT, randomFirst = true),
    )
    private data class Edit(val start: Int, val end: Int, val after: String)
    private data class Call(val start: Int, val symbol: Symbol, val line: Int)
    private data class Plan(val edits: List<Edit>, val calls: List<Call>)

    fun prepare(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> = prepare(planner, sources, oldSdk, targetSdk, writing, roots)

    fun prepareWithTrigonometry(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> = prepare(planner, sources, oldSdk, targetSdk, writing, trigonometric)

    fun prepareIntClampAndFloatCeil(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing,
            intClamp + ("ceiling_float_int" to rounded.getValue("ceiling_float_int")), "int clamp and float ceil")

    fun prepareIntClampAndFloatRounding(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing,
            intClamp + rounded.filterKeys { it in setOf("ceiling_float_int", "floor_float") },
            "int clamp and float floor/ceil")

    fun prepareIntClamp(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing, intClamp, "int clamp")

    fun prepareAbsoluteAndTrigonometry(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing, absoluteAndTrigonometry, "absolute value and trigonometry")

    fun prepareVerifiedScalarCohort(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing,
            absoluteAndTrigonometry + clamped + intClamp + rounded +
                ("wrapAngleTo180_float" to angularAndRandom.getValue("wrapAngleTo180_float")),
            "verified scalar math")

    fun prepareWorldCoordinateMotion(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing,
            (trigonometric + clamped).filterKeys { it in setOf("sin","cos","clamp_float") } +
                ("floor_double" to rounded.getValue("floor_double")),
            "trigonometry, float clamp and double coordinate floor")

    fun prepareRangedMotion(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing,
            trigonometric + clamped, "square root, trigonometry and float clamp")

    fun prepareWithClamp(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> = prepare(planner, sources, oldSdk, targetSdk, writing, clamped)

    fun prepareWithRounding(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> = prepare(planner, sources, oldSdk, targetSdk, writing, rounded, "floor/ceil")

    fun prepareAngularAndRandom(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> =
        prepare(planner, sources, oldSdk, targetSdk, writing, angularAndRandom, "degree wrap and random range")

    private fun prepare(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path, writing: Boolean, symbols: Map<String, Symbol>, operation: String = "sqrt"
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact native $operation profile" }
        val plans = try {
            planner.analyze(sources, listOf(oldSdk), "old") { graph ->
                graph.associate { scope -> scope.file to select(scope, sources.getValue(scope.file), symbols, operation) }
            }.filterValues { it.calls.isNotEmpty() }
        } catch (oldFailure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources, listOf(targetSdk), "target") { } }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw oldFailure }
            return emptyList()
        }
        if (plans.isEmpty()) return emptyList()
        require(!writing || plans.size == 1) { "Native $operation writes at most one edited Java file" }
        val staged = sources.toMutableMap()
        val expected = mutableMapOf<Path, Map<Int, Call>>()
        val ready = plans.map { (file, plan) ->
            val edits = plan.edits.sortedBy { it.start }
            require(edits.zipWithNext().none { (a, b) -> a.end > b.start }) { "Overlapping native $operation edits" }
            val bytes = StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start, it.end, it.after) }
            }.toString()
            staged[file] = bytes
            expected[file] = plan.calls.associateBy { call ->
                call.start + edits.filter { it.end <= call.start }.sumOf { it.after.length - (it.end - it.start) }
            }
            ForgeTypedRegistryFieldPlanner.Prepared(file, bytes, plan.calls.map { it.line })
        }
        planner.analyze(staged, listOf(targetSdk), "target") { graph ->
            graph.forEach { scope -> expected[scope.file]?.let { verify(scope, it, operation) } }
        }
        return ready
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.isOwner(e: Element?, owner: String): Boolean =
        e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null

    private fun ForgeTypedRegistryFieldPlanner.Scope.exact(e: Element?, owner: String, name: String, symbol: Symbol): Boolean =
        e is ExecutableElement && isOwner(e.enclosingElement, owner) && e.simpleName.contentEquals(name) &&
            e.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) && !e.isVarArgs &&
            e.typeParameters.isEmpty() && e.parameters.map { it.asType().kind } == symbol.kinds &&
            e.returnType.kind == symbol.result &&
            (!symbol.randomFirst || nativeRandom(e.parameters.first().asType()))

    private fun ForgeTypedRegistryFieldPlanner.Scope.nativeRandom(type: TypeMirror): Boolean =
        isOwner((type as? DeclaredType)?.asElement(), "java.util.Random")

    private fun ForgeTypedRegistryFieldPlanner.Scope.exactArguments(path: TreePath, args: List<ExpressionTree>, symbol: Symbol): Boolean {
        val types = args.map { trees.getTypeMirror(TreePath(path, it)) }
        if (!symbol.randomFirst) return types.map { it.kind } == symbol.kinds
        return types.size == 3 && nativeRandom(types[0]) &&
            types[1].kind == TypeKind.INT && types[2].kind == TypeKind.INT
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.span(node: Tree, text: String): IntRange {
        val s = trees.sourcePositions.getStartPosition(unit, node).toInt()
        val e = trees.sourcePositions.getEndPosition(unit, node).toInt()
        require(s >= 0 && e in (s + 1)..text.length) { "Cannot locate exact native MathHelper token" }
        return s until e
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.hold(node: Tree, text: String, reason: String): Nothing {
        throw ForgeTypedRegistryFieldPlanner.HeldField(file, unit.lineMap.getLineNumber(span(node, text).first.toLong()).toInt(), reason)
    }

    private fun select(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, symbols: Map<String, Symbol>, operation: String): Plan = with(scope) {
        val edits = linkedSetOf<Edit>()
        val calls = mutableListOf<Call>()
        val allowed = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
        val imports = mutableListOf<ImportTree>()
        fun renameOwner(t: ExpressionTree) {
            val span = span(t, source)
            val raw = source.substring(span.first, span.last + 1)
            if (raw != "MathHelper" && raw != oldOwner) hold(t, source, "Unsupported native MathHelper qualifier spelling")
            if (raw == oldOwner) edits.add(Edit(span.first, span.last + 1, newOwner))
            allowed.add(t)
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val q = node.qualifiedIdentifier.toString()
                if (node.isStatic && q.startsWith(oldOwner + "."))
                    hold(node, source, "Native MathHelper static import is outside the exact $operation profile")
                if (!node.isStatic && q == oldOwner) {
                    val t = node.qualifiedIdentifier as ExpressionTree
                    if (!isOwner(trees.getElement(TreePath(currentPath, t)), oldOwner))
                        hold(node, source, "Legacy MathHelper import lacks exact stock ownership")
                    renameOwner(t)
                    imports.add(node)
                }
                super.visitImport(node, ignored)
            }

            override fun visitMethodInvocation(node: MethodInvocationTree, ignored: Unit?) {
                val native = trees.getElement(currentPath) as? ExecutableElement
                if (native != null && isOwner(native.enclosingElement, oldOwner)) {
                    val original = native.simpleName.toString()
                    val symbol = symbols[original]
                    val selector = node.methodSelect as? MemberSelectTree
                    if (symbol == null || !exact(native, oldOwner, original, symbol) || selector == null ||
                        node.typeArguments.isNotEmpty()) {
                        hold(node, source, "Other native MathHelper uses are outside the exact $operation profile")
                    }
                    if (!exactArguments(currentPath, node.arguments, symbol))
                        hold(node, source, if (original == "clamp_float")
                            "Native clamp requires three already exact float arguments; implicit conversion is held"
                        else if (original == "clamp_int") "Native integer clamp requires three already exact int arguments; implicit conversion is held"
                        else if (symbol.randomFirst) "Native random range requires a declared java.util.Random reference and two exact int bounds"
                        else if (original == "abs" || original == "abs_int")
                            "Native absolute value requires its exact original float or int argument; implicit conversion is held"
                        else "Native $operation requires an already exact float or double argument; implicit conversion is held")
                    val recvPath = TreePath(TreePath(currentPath, selector), selector.expression)
                    if (!isOwner(trees.getElement(recvPath), oldOwner))
                        hold(node, source, "Native $operation requires an explicit stock type qualifier")
                    renameOwner(selector.expression)
                    val token = span(selector, source)
                    val end = token.last + 1
                    if (source.substring(end - original.length, end) != original)
                        hold(node, source, "Cannot locate the exact native $operation method name")
                    if (symbol.target != original) edits.add(Edit(end - original.length, end, symbol.target))
                    val start = span(node, source).first
                    calls.add(Call(start, symbol, unit.lineMap.getLineNumber(start.toLong()).toInt()))
                }
                super.visitMethodInvocation(node, ignored)
            }

            private fun requireClosed(node: ExpressionTree) {
                if (isOwner(trees.getElement(currentPath), oldOwner) && node !in allowed)
                    hold(node, source, "Native MathHelper type, method reference, or other usage is outside the exact $operation profile")
            }

            override fun visitIdentifier(node: IdentifierTree, ignored: Unit?) {
                requireClosed(node)
                super.visitIdentifier(node, ignored)
            }

            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                requireClosed(node)
                super.visitMemberSelect(node, ignored)
            }
        }.scan(unit, null)
        if (calls.isEmpty() && imports.isNotEmpty())
            hold(imports.first(), source, "Unused native MathHelper import is outside the exact $operation profile")
        return Plan(edits.toList(), calls)
    }

    private fun verify(scope: ForgeTypedRegistryFieldPlanner.Scope, expected: Map<Int, Call>, operation: String) = with(scope) {
        val seen = mutableSetOf<Int>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethodInvocation(node: MethodInvocationTree, ignored: Unit?) {
                val pos = trees.sourcePositions.getStartPosition(unit, node).toInt()
                val want = expected[pos]
                if (want != null) {
                    val select = node.methodSelect as? MemberSelectTree
                    val binds = exact(trees.getElement(currentPath), newOwner, want.symbol.target, want.symbol)
                    val exactArg = exactArguments(currentPath, node.arguments, want.symbol)
                    val qualifier = select != null &&
                        isOwner(trees.getElement(TreePath(TreePath(currentPath, select), select.expression)), newOwner)
                    if (!binds || !exactArg || !qualifier)
                        throw ForgeTypedRegistryFieldPlanner.HeldField(file, want.line,
                            "Staged native $operation changed its stock owner, descriptor, or exact argument type")
                    seen.add(pos)
                }
                super.visitMethodInvocation(node, ignored)
            }
        }.scan(unit, null)
        require(seen == expected.keys) { "Missing exact staged native $operation call" }
    }
}

internal class ForgeTypedStockSqrtPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, explicitPlanner = ForgeTypedStockSqrt::prepare,
        stagedOwner = "net.minecraft.util.math.MathHelper") {
    companion object {
        const val profile = "forge1122-typed-native-sqrt-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}


internal class ForgeTypedStockAngularRandomPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, targetAuthority,
        explicitPlanner = ForgeTypedStockSqrt::prepareAngularAndRandom,
        stagedOwner = "net.minecraft.util.math.MathHelper",
        explicitDescription = "Relocate exact stock degree wrap and random-range calls" to
            "Both pinned compilers verified exact stock methods, descriptors, and the same authored argument roles.") {
    companion object {
        const val profile = "forge1122-typed-native-math-angle-random-v1"
        private const val targetAuthority = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}

internal class ForgeTypedStockIntClampPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
        explicitPlanner = ForgeTypedStockSqrt::prepareIntClamp,
        stagedOwner = "net.minecraft.util.math.MathHelper",
        explicitDescription = "Relocate the exact stock int clamp overload" to
            "Both pinned compilers verify the (III)I descriptor and original argument types and order.") {
    companion object {
        const val profile = "forge1122-typed-native-math-int-clamp-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}

internal class ForgeTypedStockIntClampAndCeilPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, schema, profile, "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
        explicitPlanner = ForgeTypedStockSqrt::prepareIntClampAndFloatCeil,
        stagedOwner = "net.minecraft.util.math.MathHelper",
        explicitDescription = "Relocate the exact stock int clamp and float ceil in one attributed edit" to
            "Both compiler bindings and the enclosing arithmetic are retained without inserted casts.") {
    companion object {
        const val profile = "forge1122-typed-native-math-int-clamp-float-ceil-v1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.util.MathHelper", "", emptyList())
    }
}
