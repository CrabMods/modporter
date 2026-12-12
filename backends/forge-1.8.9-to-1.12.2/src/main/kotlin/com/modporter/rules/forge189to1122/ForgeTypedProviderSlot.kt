package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/**
 * WorldProvider.getDimensionId() and getDimension() are distinct virtual slots.
 * Bind the former to its early, same-descriptor ABI without touching the latter.
 */
internal object ForgeTypedProviderSlot {
    const val profile = "forge1122-typed-incremental-provider-slot-v1"
    const val module = "forge1122-provider-slot-runtime/1"
    const val sha = "ffd7e4f8a1691655bd2208e0d36d4168a485ae3c8a2cfa72ce2fbb769766c222"
    const val prefix = "providerSlot|"
    const val helper = "com.modporter.runtime.forge1122.dimension.ProviderId"
    const val abi = "forge1122-world-provider-id/1"
    private const val world = "net.minecraft.world.World"
    private const val provider = "net.minecraft.world.WorldProvider"
    private const val legacy = "getDimensionId"

    data class Site(val from: Int, val to: Int, val line: Int, val receiver: String, val binding: String)
    fun replacement(receiver: String) = "$helper.read(\"$abi\", $receiver)"

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean): List<Site> {
        val (file, unit, trees) = scope
        val pkg = unit.packageName?.toString().orEmpty()
        require(pkg != "com.modporter" && !pkg.startsWith("com.modporter.") &&
            (!old || "com.modporter.runtime" !in text && "modporter_provider_slot_1122" !in text)) {
            "Competing provider runtime reference or source namespace"
        }
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun stop(t: Tree, why: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), why)
        fun literal(t: Tree): String {
            val a = start(t)
            val b = end(t)
            if (a < 0 || b <= a || b > text.length) stop(t, "Unavailable provider expression span")
            return text.substring(a, b)
        }
        fun native(e: Element?, type: String) = e is TypeElement && e.qualifiedName.contentEquals(type) &&
            trees.getPath(e) == null
        fun typed(p: TreePath, name: String): Boolean {
            val type = trees.getTypeMirror(p) as? DeclaredType ?: return false
            return native(type.asElement(), name) && type.typeArguments.isEmpty()
        }
        fun value(path: TreePath, type: String, host: Element): String {
            val t = path.leaf
            val e = trees.getElement(path) as? VariableElement ?: stop(t, "Expected a bound provider or world value")
            if (!typed(path, type) || e.asType().toString() != type) stop(t, "Expected the exact native value type")
            val name = e.simpleName.toString()
            val qualified = t is MemberSelectTree && t.expression is IdentifierTree &&
                (t.expression as IdentifierTree).name.contentEquals("this") && literal(t) == "this.$name"
            if (t is IdentifierTree && literal(t) == name &&
                e.kind in setOf(ElementKind.LOCAL_VARIABLE, ElementKind.PARAMETER) && e.enclosingElement == host)
                return "local/${e.kind}/$type/$name"
            if ((qualified || t is IdentifierTree && literal(t) == name) && e.kind == ElementKind.FIELD &&
                e.enclosingElement == host.enclosingElement && Modifier.PRIVATE in e.modifiers &&
                Modifier.STATIC !in e.modifiers)
                return "field/${e.enclosingElement}/$type/$name"
            stop(t, "Only local variables, formal parameters and private instance fields are provider carriers")
        }
        fun receiver(p: TreePath, host: Element): String {
            val expression = p.leaf
            val e = trees.getElement(p)
            if (expression is MemberSelectTree && expression.identifier.contentEquals("provider") &&
                e is VariableElement && e.kind == ElementKind.FIELD && native(e.enclosingElement, world)) {
                val w = TreePath(p, expression.expression)
                if (e.modifiers != setOf(Modifier.PUBLIC, Modifier.FINAL) || !typed(p, provider) ||
                    literal(expression) != literal(w.leaf) + ".provider") stop(expression, "Unverified World.provider slot")
                return "world/" + value(w, world, host)
            }
            return value(p, provider, host)
        }
        fun sourceMethod(e: Element?): Boolean = e is ExecutableElement && native(e.enclosingElement, provider) &&
            e.simpleName.contentEquals(legacy) && e.parameters.isEmpty() &&
            e.returnType.toString() == "int" && e.modifiers == setOf(Modifier.PUBLIC)

        object : TreePathScanner<Unit, Unit>() {
            override fun visitClass(t: ClassTree, state: Unit?) {
                // These callers need no compile overlay. Source providers with their own linkage
                // contract require a separate migration, even if no helper would be emitted nearby.
                if (old) {
                    var e = trees.getElement(currentPath) as? TypeElement
                    while (e != null) {
                        if (native(e, provider)) stop(t, "Provider declarations require separate override attribution")
                        e = (e.superclass as? DeclaredType)?.asElement() as? TypeElement
                    }
                }
                super.visitClass(t, state)
            }

            override fun visitMemberReference(t: MemberReferenceTree, state: Unit?) {
                if (old && sourceMethod(trees.getElement(currentPath)))
                    stop(t, "Escaped provider method references require their own receiver binding")
                super.visitMemberReference(t, state)
            }

            override fun visitMethodInvocation(t: MethodInvocationTree, state: Unit?) {
                val p = currentPath
                val e = trees.getElement(p) as? ExecutableElement
                val match = if (old) sourceMethod(e) else e != null && native(e.enclosingElement, helper)
                if (match) {
                    val select = t.methodSelect as? MemberSelectTree ?: stop(t, "Expected an explicit provider receiver")
                    if (t.typeArguments.isNotEmpty()) stop(t, "Explicit type arguments on the provider call")
                    val enclosing = generateSequence(p.parentPath) { it.parentPath }.firstOrNull {
                        it.leaf is MethodTree || it.leaf is LambdaExpressionTree || it.leaf is ClassTree
                    }
                    val host = enclosing?.let { trees.getElement(it) } as? ExecutableElement
                    if (host == null || host.kind != ElementKind.METHOD || enclosing?.leaf !is MethodTree)
                        stop(t, "Expected a method body outside lambdas and initializers")
                    val recv = if (old) {
                        TreePath(TreePath(p, select), select.expression)
                    } else {
                        if (e == null || !e.simpleName.contentEquals("read") || e.returnType.toString() != "int" ||
                            e.modifiers != setOf(Modifier.PUBLIC, Modifier.STATIC) ||
                            e.parameters.map { it.asType().toString() } != listOf("java.lang.String", provider) ||
                            t.arguments.size != 2 || (t.arguments[0] as? LiteralTree)?.value != abi ||
                            !native(trees.getElement(TreePath(TreePath(p, select), select.expression)), helper))
                            stop(t, "Target provider call did not bind the pinned ABI")
                        TreePath(p, t.arguments[1])
                    }
                    val shape = receiver(recv, host)
                    val value = literal(recv.leaf)
                    val expected = if (old) "$value.$legacy()" else replacement(value)
                    if (literal(t) != expected) stop(t, "Cannot preserve provider comments or selector boundaries")
                    sites += Site(start(t), end(t), line(t), value, shape)
                }
                super.visitMethodInvocation(t, state)
            }
        }.scan(unit, Unit)
        return sites
    }
}
