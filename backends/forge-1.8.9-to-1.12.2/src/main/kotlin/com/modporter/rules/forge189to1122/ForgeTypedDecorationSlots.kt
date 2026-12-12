package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Direct fields on the event, not virtual getters, placement coordinates or the event producer. */
internal object ForgeTypedDecorationSlots {
    const val profile = "forge1122-typed-incremental-decoration-slots-v1"
    const val version = "2.2.0"
    const val coordinate = "com.modporter:forge1122-legacy-runtime:$version"
    const val prefix = "decoration|"
    const val helper = ForgeNativeEventSlots.prefix + "NativeDecorationSlots"
    const val abi = "forge1122-native-decoration-slots/2"
    private const val base = "net.minecraftforge.event.terraingen.DecorateBiomeEvent"
    private const val nested = "$base.Decorate"
    private const val kind = "$nested.EventType"

    data class Site(val from: Int, val to: Int, val line: Int, val role: String, val binding: String)
    fun replacement(role: String): String {
        val (operation, receiver) = role.removePrefix(prefix).split('|')
        return "$helper.$operation(\"$abi\", $receiver)"
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean,
                carriers: ForgeTypedCoordinateCarrier.Bindings): List<Site> {
        val (file, unit, trees) = scope
        require(!old || "modporter_legacy_runtime_1122" !in text) { "Competing legacy runtime declaration" }
        val position = if (old) "net.minecraft.util.BlockPos" else "net.minecraft.util.math.BlockPos"
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree, why: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), why)
        fun check(t: Tree, valid: Boolean) {
            if (!valid) hold(t, "Decoration slot has an unsupported receiver, selector, consumer or ABI")
        }
        fun exact(t: Tree, content: String) {
            val a = start(t)
            val b = end(t)
            check(t, a >= 0 && b in (a + 1)..text.length && text.substring(a, b) == content)
        }
        fun native(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun nativeType(path: TreePath, name: String): Boolean {
            val t = trees.getTypeMirror(path) as? DeclaredType ?: return false
            return t.typeArguments.isEmpty() && native(t.asElement(), name)
        }

        fun consumer(path: TreePath, type: Boolean): String {
            val parent = path.parentPath
            val t = path.leaf
            if (type) {
                // Expansion of the target enum changes ordinals. Only identity with a bound
                // constant is admitted, never switch tables, ordinal conversion or a getter.
                val comparison = parent.leaf as? BinaryTree ?: hold(t, "Expected decoration type identity test")
                check(t, comparison.kind == Tree.Kind.EQUAL_TO || comparison.kind == Tree.Kind.NOT_EQUAL_TO)
                val left = comparison.leftOperand === t
                val other = (if (left) comparison.rightOperand else comparison.leftOperand) as? MemberSelectTree
                    ?: hold(t, "Expected an explicit native decoration enum constant")
                val otherPath = TreePath(parent, other)
                val constant = trees.getElement(otherPath) as? VariableElement ?: hold(t, "No decoration enum binding")
                check(t, constant.kind == ElementKind.ENUM_CONSTANT && native(constant.enclosingElement, kind) &&
                    nativeType(otherPath, kind) && native(trees.getElement(TreePath(otherPath, other.expression)), kind))
                return "enum/${comparison.kind}/$left/${constant.simpleName}"
            }
            val allocation = parent.leaf as? NewClassTree ?: hold(t, "Expected an integer snapshot of the event origin")
            val ctor = trees.getElement(parent) as? ExecutableElement ?: hold(t, "Unresolved position consumer")
            check(t, allocation.arguments.singleOrNull() === t && allocation.enclosingExpression == null &&
                allocation.classBody == null && allocation.typeArguments.isEmpty() &&
                ctor.kind == ElementKind.CONSTRUCTOR && ctor.parameters.map { it.asType().toString() } == listOf(position) &&
                trees.getPath(ctor) != null && !ctor.isVarArgs)
            carriers.consumes(ctor)
            return "snapshot/${ctor.enclosingElement}"
        }

        fun bind(path: TreePath, recv: TreePath, type: Boolean) {
            val t = path.leaf
            val event = trees.getElement(recv) as? VariableElement ?: hold(t, "Missing method parameter")
            val hostPath = generateSequence(path.parentPath) { it.parentPath }.firstOrNull {
                it.leaf is MethodTree || it.leaf is ClassTree || it.leaf is LambdaExpressionTree
            }
            val host = hostPath?.let { trees.getElement(it) } as? ExecutableElement
            val eventType = event.asType().toString()
            check(t, host?.kind == ElementKind.METHOD && hostPath?.leaf is MethodTree &&
                recv.leaf is IdentifierTree && event.kind == ElementKind.PARAMETER && event.enclosingElement == host &&
                (eventType == nested || !type && eventType == base) && nativeType(recv, eventType) &&
                nativeType(path, if (type) kind else position))
            val name = event.simpleName.toString()
            val field = if (type) "type" else "pos"
            val operation = if (type) "type" else "origin"
            val role = prefix + operation + "|" + name
            exact(t, if (old) "$name.$field" else replacement(role))
            sites += Site(start(t), end(t), line(t), role, "$eventType/$name/${consumer(path, type)}")
        }

        fun slot(e: Element?): Boolean? {
            if (e !is VariableElement || e.kind != ElementKind.FIELD) return null
            return when {
                native(e.enclosingElement, nested) && e.simpleName.contentEquals("type") -> true
                native(e.enclosingElement, base) && e.simpleName.contentEquals("pos") -> false
                else -> null
            }
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                if (old && slot(trees.getElement(currentPath)) != null)
                    hold(t, "An unqualified event field has no verified receiver")
                super.visitIdentifier(t, v)
            }
            override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                if (old) {
                    val e = trees.getElement(currentPath)
                    slot(e)?.let {
                        check(t, e.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL))
                        bind(currentPath, TreePath(currentPath, t.expression), it)
                    }
                }
                super.visitMemberSelect(t, v)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                if (!old) {
                    val e = trees.getElement(currentPath) as? ExecutableElement
                    if (e != null && native(e.enclosingElement, helper)) {
                        val type = e.simpleName.contentEquals("type")
                        val select = t.methodSelect as? MemberSelectTree ?: hold(t, "Missing qualified decoration helper")
                        val receiver = TreePath(TreePath(currentPath, select), select.expression)
                        check(t, native(trees.getElement(receiver), helper) && (type || e.simpleName.contentEquals("origin")) &&
                            e.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) && !e.isVarArgs &&
                            e.parameters.map { it.asType().toString() } == listOf("java.lang.String", if (type) nested else base) &&
                            e.returnType.toString() == (if (type) kind else position) && t.arguments.size == 2 &&
                            t.typeArguments.isEmpty() && (t.arguments[0] as? LiteralTree)?.value == abi)
                        bind(currentPath, TreePath(currentPath, t.arguments[1]), type)
                    }
                }
                super.visitMethodInvocation(t, v)
            }
        }.scan(unit, null)
        return sites
    }
}
