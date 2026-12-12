package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/**
 * Link a live JavaFML owner to the *same* configuration and index
 * declarations as the player and equipment readers. Registration on a
 * second holder or a callback on a look-alike bus cannot discharge this.
 */
internal class Forge1165StatePackage(
    private val task: JavacTask,
    private val trees: Trees,
    private val old: Boolean,
    private val unit: CompilationUnitTree,
    private val owner: TypeElement,
    private val config: TypeElement,
    private val manager: TypeElement,
    private val switches: TypeElement?,
) {
    companion object {
        const val profile = "forge-native-java-state-package-v1"
        const val annotation = "net.minecraftforge.fml.common.Mod"
        val jars = listOf(setOf("f159657015dcd6512f68d2e589ba81aa94288a0a63c2fe5be7baa443ce9ffac3"))
    }
    private val bus = native("net.minecraftforge.eventbus.api.IEventBus")
    private val context = native("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
    private val loading = native("net.minecraftforge.fml.ModLoadingContext")
    private val event = native(if (old) "net.minecraftforge.fml.config.ModConfig.ModConfigEvent"
        else "net.minecraftforge.fml.event.config.ModConfigEvent")
    private val spec = native("net.minecraftforge.common.ForgeConfigSpec.BooleanValue")
    private val value = native("net.minecraftforge.common.ForgeConfigSpec.ConfigValue")
    private val public = setOf(Modifier.PUBLIC)
    private val exposed = setOf(Modifier.PUBLIC, Modifier.STATIC)
    private val writes = mutableSetOf<Element>()
    private val trace = mutableListOf<String>()
    private fun native(name: String) = requireNotNull(task.elements.getTypeElement(name)).also {
        require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
    }
    private fun sym(t: Tree) =
        requireNotNull(trees.getElement(requireNotNull(TreePath.getPath(unit, t))))
    private fun direct(t: Tree) = sym(t).also { require(t is IdentifierTree) }
    private fun invoke(t: Tree): Pair<ExecutableElement, ExpressionTree> {
        require(t is MethodInvocationTree && t.typeArguments.isEmpty())
        val m = sym(t) as ExecutableElement
        require(m.parameters.size == t.arguments.size && !m.isVarArgs)
        return m to (t.methodSelect as MemberSelectTree).expression
    }
    private fun source(line: StatementTree) = (line as ExpressionStatementTree).expression
    private fun effect(t: AssignmentTree) {
        requireNotNull(switches)
        val target = t.variable as MemberSelectTree
        val assigned = sym(target)
        require(direct(target.expression) == switches && assigned.enclosingElement == switches &&
            assigned.modifiers == exposed && assigned.asType().kind == TypeKind.BOOLEAN && writes.add(assigned))
        val (get, read) = invoke(t.expression)
        require(get.enclosingElement == value && get.simpleName.contentEquals("get") && get.parameters.isEmpty())
        val path = read as MemberSelectTree
        val origin = path.expression as MemberSelectTree
        val root = sym(origin)
        val field = sym(path)
        require(direct(origin.expression) == config && root.enclosingElement == config &&
            root.modifiers == exposed + Modifier.FINAL && field.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL) &&
            task.types.isSameType(field.asType(), spec.asType()) &&
            task.types.isSameType(root.asType(), field.enclosingElement.asType()))
        trace.add("flag:" + root.simpleName + ":" + field.simpleName + ":" + assigned.simpleName)
    }
    private fun reload(n: MethodTree) {
        // The shared listener proof already bound the complete owner-ID condition.
        val gate = n.body.statements.single() as IfTree
        val actions = (gate.thenStatement as BlockTree).statements.map(::source)
        // Watcher notifications may repeat during close. Do not admit counters,
        // additional effects or assumptions about the exact event count.
        require(actions.firstOrNull() is MethodInvocationTree && actions.drop(1).all { it is AssignmentTree }) {
            "Expected the verified index refresh followed only by direct flag assignments"
        }
        val (m, name) = invoke(actions.first())
        require(direct(name) == manager && m.enclosingElement == manager && m.modifiers == exposed &&
            m.returnType.kind == TypeKind.VOID && m.parameters.isEmpty())
        trace.add("refresh:" + manager.qualifiedName + "#" + m.simpleName)
        for (t in actions.drop(1)) effect(t as AssignmentTree)
        val flags = switches?.enclosedElements.orEmpty().filter { it.kind == ElementKind.FIELD }.toSet()
        require(writes == flags) { "Every declared switch must be refreshed once" }
    }
    private fun constructor(n: MethodTree, methods: Set<Element>) {
        val statements = n.body.statements.map(::source)
        val init = statements.first() as MethodInvocationTree
        require(init.methodSelect.toString() == "super" && init.arguments.isEmpty() &&
            sym(init).enclosingElement == native("java.lang.Object") &&
            trees.sourcePositions.getEndPosition(unit, init) == -1L)
        val subscribed = mutableSetOf<Element>()
        for (t in statements.drop(1)) {
            val (method, receiver) = invoke(t)
            if (method.enclosingElement == loading) {
                // Exact declaration, slot and holder checked in ConfigPackageBindings.
                require(subscribed.isEmpty() && method.simpleName.contentEquals("registerConfig"))
                continue
            }
            require(method.enclosingElement == bus && method.simpleName.contentEquals("addListener"))
            val (eventBus, active) = invoke(receiver)
            val (get, type) = invoke(active)
            require(eventBus.enclosingElement == context && eventBus.simpleName.contentEquals("getModEventBus") &&
                eventBus.parameters.isEmpty() && get.enclosingElement == context &&
                get.simpleName.contentEquals("get") && get.parameters.isEmpty() && direct(type) == context)
            val link = (t as MethodInvocationTree).arguments.single() as MemberReferenceTree
            val ref = link.qualifierExpression
            require(ref is IdentifierTree && ref.name.contentEquals("this") && link.typeArguments.isNullOrEmpty() &&
                link.mode == MemberReferenceTree.ReferenceMode.INVOKE && subscribed.add(sym(link)))
            trace.add("subscriber:" + sym(link).simpleName)
        }
        require(subscribed == methods) { "Registration must subscribe the exact configuration listener" }
    }
    fun bind(marker: Path, file: Path, code: String, id: String, units: List<CompilationUnitTree>,
             declarations: CompilationUnitTree, proof: String): Pair<String, List<String>> {
        val listener = Forge1165ConfigListenerPass(marker, directContext = true)
        val (rendered, role) = listener.typedCallback(task, trees, old, file, unit, code)
        val identity = mapOf(unit.sourceFile.toUri() to listOf(role),
            declarations.sourceFile.toUri() to listOf(proof))
        trace.addAll(Forge1165ConfigPackageBindings(task, trees, old).verify(units, identity, id))
        trace.add(role)
        val c = unit.typeDecls.single() as ClassTree
        require(c.extendsClause == null && c.implementsClause.isEmpty() && c.typeParameters.isEmpty() &&
            owner.modifiers in setOf(public, public + Modifier.FINAL) &&
            direct(c.modifiers.annotations.single().annotationType) == native(annotation))
        val methods = mutableSetOf<Element>()
        val fields = c.members.filterIsInstance<VariableTree>()
        val entries = c.members.filterIsInstance<MethodTree>()
        require(c.members.size == fields.size + entries.size)
        require(fields.size == 1) {
            "Only the owner ID is supported; configuration watchers can deliver additional notifications during unload"
        }
        val field = fields.single()
        val v = sym(field) as VariableElement
        require(v.modifiers == exposed + Modifier.FINAL && field.modifiers.annotations.isEmpty() &&
            (field.initializer as LiteralTree).value == id && v.constantValue == id)
        val ctor = entries.single { it.returnType == null }
        require(sym(ctor).modifiers == public && ctor.parameters.isEmpty() && entries.size == 2) {
            "The active owner must consist of its registration constructor and one private configuration listener"
        }
        for (m in entries) {
            val e = sym(m) as ExecutableElement
            require(m.modifiers.annotations.isEmpty() && m.typeParameters.isEmpty() && m.throws.isEmpty() &&
                !e.isVarArgs && m.receiverParameter == null)
            if (m === ctor) continue
            require(e.modifiers == setOf(Modifier.PRIVATE) && e.returnType.kind == TypeKind.VOID &&
                m.parameters.single().modifiers.annotations.isEmpty() && methods.add(e))
            require(task.types.isSameType(e.parameters.single().asType(), event.asType()))
            reload(m)
        }
        constructor(ctor, methods)
        return rendered to trace
    }
}
