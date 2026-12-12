package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** A direct fresh-coordinate read, not an IBlockAccess alias, placement call or ray operation. */
internal object ForgeTypedWorldRead {
    const val profile = "forge1122-typed-incremental-world-read-v1"
    const val module = "forge1122-scoped-world-read-runtime/1"
    const val sha = "99d6427808ae703a9631c20789be5e1961c650e4f3228cef35f35538a11b8780"
    const val prefix = "worldRead|"
    const val helper = "com.modporter.runtime.forge1122.blockread.NativeBlockRead"
    const val abi = "forge1122-native-world-read/1"
    private const val world = "net.minecraft.world.World"
    private const val blockState = "net.minecraft.block.state.IBlockState"

    data class Site(val from: Int, val to: Int, val line: Int, val role: String, val binding: String)
    fun replacement(role: String): String {
        val (receiver, position) = role.removePrefix(prefix).split('|')
        return "$helper.read(\"$abi\", $receiver, $position)"
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean,
                carriers: ForgeTypedCoordinateCarrier.Bindings): List<Site> {
        val (file, unit, trees) = scope
        require(!old || "modporter_blockread_1122" !in text) { "Competing world read runtime declaration" }
        val position = if (old) "net.minecraft.util.BlockPos" else ForgeTypedCoordinateCarrier.targetType
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
            file, line(t), "Expected an exact virtual World read, a verified fresh carrier and a typed state sink")
        fun expect(t: Tree, valid: Boolean) { if (!valid) hold(t) }
        fun native(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        fun symbol(t: Tree) = trees.getElement(path(t)) ?: hold(t)
        fun typed(t: Tree, name: String): Boolean {
            val type = trees.getTypeMirror(path(t)) as? DeclaredType ?: return false
            return native(type.asElement(), name) && type.typeArguments.isEmpty()
        }
        fun exact(t: Tree, content: String) {
            val a = start(t)
            val b = end(t)
            expect(t, a >= 0 && b in (a + 1)..text.length && text.substring(a, b) == content)
        }
        fun sourceRead(m: Element?) = m is ExecutableElement && native(m.enclosingElement, world) &&
            m.simpleName.contentEquals("getBlockState")

        fun check(t: MethodInvocationTree, p: TreePath, m: ExecutableElement) {
            val select = t.methodSelect as? MemberSelectTree ?: hold(t)
            expect(t, t.typeArguments.isEmpty() && !m.isVarArgs && m.typeParameters.isEmpty() &&
                m.returnType.toString() == blockState && typed(t, blockState))
            val receiver: ExpressionTree
            if (old) {
                expect(t, m.parameters.map { it.asType().toString() } == listOf(position) &&
                    m.modifiers == setOf(Modifier.PUBLIC) && t.arguments.size == 1)
                receiver = select.expression
            } else {
                expect(t, native(symbol(select.expression), helper) && m.simpleName.contentEquals("read") &&
                    m.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) &&
                    m.parameters.map { it.asType().toString() } == listOf("java.lang.String", world, position) &&
                    t.arguments.size == 3 && (t.arguments.first() as? LiteralTree)?.value == abi)
                receiver = t.arguments[1]
            }
            val methodPath = generateSequence(p.parentPath) { it.parentPath }.firstOrNull {
                it.leaf is MethodTree || it.leaf is LambdaExpressionTree || it.leaf is ClassTree
            } ?: hold(t)
            val host = trees.getElement(methodPath) as? ExecutableElement ?: hold(t)
            val owner = host.enclosingElement as? TypeElement ?: hold(t)
            expect(t, methodPath.leaf is MethodTree && host.kind == ElementKind.METHOD &&
                owner.nestingKind == NestingKind.TOP_LEVEL && owner.typeParameters.isEmpty() &&
                host.typeParameters.isEmpty() && !host.isVarArgs)
            val sink = when (val consumer = p.parentPath.leaf) {
                is VariableTree -> {
                    val value = symbol(consumer) as? VariableElement ?: hold(t)
                    expect(t, consumer.initializer === t && value.kind == ElementKind.LOCAL_VARIABLE &&
                        value.enclosingElement == host && typed(consumer.type, blockState))
                    "local/" + value.simpleName
                }
                is ReturnTree -> {
                    expect(t, consumer.expression === t && host.returnType.toString() == blockState)
                    "return"
                }
                else -> hold(t)
            }

            val target = symbol(receiver) as? VariableElement ?: hold(t)
            val name = target.simpleName.toString()
            val explicit = receiver is MemberSelectTree && receiver.expression is IdentifierTree &&
                (receiver.expression as IdentifierTree).name.contentEquals("this")
            expect(receiver, typed(receiver, world) && target.asType().toString() == world)
            if (target.kind == ElementKind.FIELD) {
                expect(receiver, target.enclosingElement == owner && (explicit || receiver is IdentifierTree) &&
                    target.modifiers - Modifier.FINAL == setOf(Modifier.PRIVATE))
            } else {
                expect(receiver, receiver is IdentifierTree && target.enclosingElement == host &&
                    target.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE))
            }
            val receiverText = if (explicit) "this.$name" else name
            exact(receiver, receiverText)

            val projection = t.arguments.last() as? MethodInvocationTree ?: hold(t)
            val projector = symbol(projection) as? ExecutableElement ?: hold(projection)
            val carrier = projector.enclosingElement as? TypeElement ?: hold(projection)
            val parameter = (projection.methodSelect as? MemberSelectTree)?.expression as? IdentifierTree ?: hold(projection)
            val argument = symbol(parameter) as? VariableElement ?: hold(projection)
            expect(projection, argument.kind == ElementKind.PARAMETER && argument.enclosingElement == host &&
                (argument.asType() as? DeclaredType)?.asElement() == carrier && carrier.typeParameters.isEmpty() &&
                carrier.nestingKind == NestingKind.TOP_LEVEL && trees.getPath(projector) != null &&
                projector.parameters.isEmpty() && projector.typeParameters.isEmpty() &&
                projector.modifiers == setOf(Modifier.PUBLIC) && typed(projection, position) &&
                projector.returnType.toString() == position && projection.arguments.isEmpty() &&
                projection.typeArguments.isEmpty())
            val argumentText = "${argument.simpleName}.${projector.simpleName}()"
            val role = "$prefix$receiverText|$argumentText"
            exact(t, if (old) "$receiverText.getBlockState($argumentText)" else replacement(role))
            val binding = listOf(owner.qualifiedName, host.simpleName, host.parameters.map { it.asType() },
                host.returnType, target.kind, name, carrier.qualifiedName, projector.simpleName,
                host.parameters.indexOf(argument), sink).joinToString("/")
            carriers.read(t, projector, binding)
            sites += Site(start(t), end(t), line(t), role, binding)
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitClass(t: ClassTree, v: Unit?) {
                if (old) {
                    var e = trees.getElement(currentPath) as? TypeElement
                    while (e != null) {
                        if (native(e, world)) hold(t)
                        e = (e.superclass as? DeclaredType)?.asElement() as? TypeElement
                    }
                }
                super.visitClass(t, v)
            }
            override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                if (old && sourceRead(trees.getElement(currentPath))) hold(t)
                super.visitMemberReference(t, v)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                if (method != null && (if (old) sourceRead(method) else native(method.enclosingElement, helper)))
                    check(t, currentPath, method)
                super.visitMethodInvocation(t, v)
            }
        }.scan(unit, Unit)
        return sites
    }
}
