package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/**
 * The base event moved out of ModConfig. Rebind only a private, directly subscribed
 * listener whose only use of the event is the native configuration owner-ID guard.
 * Registration, event dispatch and guarded actions stay intact. Only the separate
 * declarations profile can specialize an independently proved stock spec graph.
 */
internal class Forge1165ConfigListenerPass(
    marker: Path, private val directContext: Boolean = false, private val declarations: Boolean = false,
    private val packaged: Boolean = false,
) : Forge1165FmlOwnerPass(
    marker, when {
        packaged -> Forge1165ConfigPackage.profile
        declarations -> declarationsProfile
        directContext -> contextProfile
        else -> profile
    }, 2,
    if (packaged) "JavaFML configuration package"
    else if (declarations) "Forge stock configuration declarations" else "Forge configuration listener ownership",
    if (packaged) "Verify the JavaFML owner, native registration graph and literal language package"
    else if (declarations) "Require a closed native builder graph and directly attributable configuration roles"
    else "Require one private, directly registered mod config listener with an exact getConfig().getModId() guard",
    if (declarations) "Make the native empty-comment fallback explicit only in fresh stock declarations"
    else "Move only the configuration event parameter while preserving its stock subscription and guarded effects",
) {
    override val extraTargetInputs = if (directContext) 2 else 1
    override val optionalLibraryPairs = if (directContext) 3 else 0
    override fun openInputs(source: List<Path>, target: List<Path>) =
        if (directContext) {
            require(!declarations || (source.size == 5 && target.size == 7)) { "Configuration declaration pairs required" }
            Forge1165TranslatableConstructorPass.openNativeConfigContextComponents(
                source[0], target[0], source[1], target[1], target[2], target[3], source.drop(2), target.drop(4),
            )
        } else {
            Forge1165TranslatableConstructorPass.openNativeConfigComponents(
                source[0], target[0], source[1], target[1], target[2],
            )
        }

    override fun binder(
        task: JavacTask, trees: Trees, old: Boolean, execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row {
        fun native(name: String): TypeElement {
            val type = requireNotNull(task.elements.getTypeElement(name))
            require(trees.getPath(type) == null && Modifier.PUBLIC in type.modifiers) { "Expected a native declared type: $name" }
            return type
        }
        val event = native(if (old) oldOwner else newOwner)
        val config = native(configName)
        val base = native("net.minecraftforge.eventbus.api.Event")
        val bus = native("net.minecraftforge.eventbus.api.IEventBus")
        val marker = native(if (old) "net.minecraftforge.fml.event.lifecycle.IModBusEvent" else "net.minecraftforge.fml.event.IModBusEvent")
        val string = native("java.lang.String")
        val consumer = native("java.util.function.Consumer")
        // ErrorType is assignable to arbitrary Java declarations, including the moved old owner.
        fun same(a: javax.lang.model.type.TypeMirror, b: TypeElement) =
            a.kind == TypeKind.DECLARED && task.types.isSameType(a, b.asType())
        fun method(type: TypeElement, name: String, count: Int) =
            type.enclosedElements.filterIsInstance<ExecutableElement>().single {
                it.simpleName.contentEquals(name) && it.parameters.size == count &&
                    Modifier.PUBLIC in it.modifiers && Modifier.STATIC !in it.modifiers
            }
        val getConfig = method(event, "getConfig", 0)
        val getId = method(config, "getModId", 0)
        val equals = method(string, "equals", 1)
        val listen = method(bus, "addListener", 1)
        require(event.kind == ElementKind.CLASS && same(event.superclass, base) &&
            event.interfaces.any { same(it, marker) } && same(getConfig.returnType, config) &&
            same(getId.returnType, string) && bus.kind == ElementKind.INTERFACE &&
            task.types.isSameType(task.types.erasure(listen.parameters.single().asType()), task.types.erasure(consumer.asType()))) {
            "The native event, config accessor, or event bus contract changed"
        }

        // A second, separately pinned producer supplies both @Mod and the Java language context on Forge 40.
        val context = if (directContext) native("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext") else null
        val mod = if (directContext) native("net.minecraftforge.fml.common.Mod") else null
        val getContext = context?.let { type ->
            type.enclosedElements.filterIsInstance<ExecutableElement>().single {
                it.simpleName.contentEquals("get") && it.parameters.isEmpty() &&
                    Modifier.PUBLIC in it.modifiers && Modifier.STATIC in it.modifiers && same(it.returnType, type)
            }
        }
        val getBus = context?.let { method(it, "getModEventBus", 0) }
        val modId = mod?.let { method(it, "value", 0) }
        if (directContext) require(mod?.kind == ElementKind.ANNOTATION_TYPE &&
            same(requireNotNull(modId).returnType, string) && same(requireNotNull(getBus).returnType, bus))

        val specs = if (declarations) Forge1165ConfigDeclarationBindings(task, trees, old) else null
        return { input, unit ->
            val hits = mutableListOf<Hit>()
            val allowed = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree, Boolean>())
            val uses = mutableMapOf<Element, MutableList<TreePath>>()
            val references = mutableMapOf<Element, MutableList<TreePath>>()
            val methods = mutableListOf<TreePath>()
            val calls = mutableSetOf<Element>()
            val pos = trees.sourcePositions
            val pkg = unit.packageName?.toString().orEmpty()
            var blocked = pkg == "net.minecraftforge" || pkg.startsWith("net.minecraftforge.") ||
                (directContext && configPackages.any { pkg == it || pkg.startsWith("$it.") })
            fun mark(tree: Tree) = execution.match(ruleId, input.file,
                unit.lineMap.getLineNumber(pos.getStartPosition(unit, tree).coerceAtLeast(0)).toInt())
            fun refuse(tree: Tree) {
                blocked = true
                hits.add(Hit(mark(tree), null, emptyList()))
            }
            object : TreePathScanner<Unit, Unit>() {
                private fun remember() {
                    val symbol = trees.getElement(currentPath) ?: return
                    if (symbol == event || symbol.kind == ElementKind.PARAMETER ||
                        symbol.kind == ElementKind.FIELD || symbol is ExecutableElement) {
                        uses.getOrPut(symbol) { mutableListOf() }.add(currentPath)
                    }
                }
                override fun visitIdentifier(t: IdentifierTree, x: Unit) {
                    remember()
                    super.visitIdentifier(t, x)
                }
                override fun visitMemberSelect(t: MemberSelectTree, x: Unit) {
                    remember()
                    super.visitMemberSelect(t, x)
                }
                override fun visitMethod(t: MethodTree, x: Unit) {
                    methods.add(currentPath)
                    super.visitMethod(t, x)
                }
                override fun visitMethodInvocation(t: MethodInvocationTree, x: Unit) {
                    trees.getElement(currentPath)?.let { calls.add(it) }
                    super.visitMethodInvocation(t, x)
                }
                override fun visitMemberReference(t: MemberReferenceTree, x: Unit) {
                    trees.getElement(currentPath)?.let { references.getOrPut(it) { mutableListOf() }.add(currentPath) }
                    super.visitMemberReference(t, x)
                }
                override fun visitImport(t: ImportTree, x: Unit) {
                    val key = t.qualifiedIdentifier.toString()
                    if (key == oldOwner || key.startsWith("$oldOwner.") || key.startsWith("$newOwner.") ||
                        key in setOf("$configName.*", "$configName.Loading", "$configName.Reloading", newOwner))
                        refuse(t)
                }
                override fun visitLiteral(t: LiteralTree, x: Unit) {
                    if (t.value in setOf(oldOwner, oldBinary, newOwner)) refuse(t)
                    super.visitLiteral(t, x)
                }
            }.scan(unit, Unit)

            fun stockBus(receiver: TreePath, ctor: ExecutableElement, owner: TypeElement): Boolean {
                if (!directContext) return receiver.leaf is IdentifierTree &&
                    trees.getElement(receiver)?.kind == ElementKind.PARAMETER
                if (Modifier.PUBLIC !in owner.modifiers || Modifier.ABSTRACT in owner.modifiers ||
                    Modifier.PUBLIC !in ctor.modifiers || ctor.parameters.isNotEmpty() ||
                    owner.enclosedElements.count { it.kind == ElementKind.CONSTRUCTOR } != 1) return false
                // Type-qualified static get(), not an expression whose evaluation could have side effects.
                fun direct(path: TreePath, declaration: ExecutableElement?): TreePath? {
                    val invocation = path.leaf as? MethodInvocationTree ?: return null
                    val selection = invocation.methodSelect as? MemberSelectTree ?: return null
                    if (declaration == null || trees.getElement(path) != declaration ||
                        invocation.arguments.isNotEmpty() || invocation.typeArguments.isNotEmpty()) return null
                    return TreePath(TreePath(path, selection), selection.expression)
                }
                val scope = direct(receiver, getBus) ?: return false
                val qualifier = direct(scope, getContext) ?: return false
                return trees.getElement(qualifier) == context && same(trees.getTypeMirror(scope), requireNotNull(context))
            }
            fun subscribed(member: ExecutableElement, owner: TypeElement): Boolean {
                val refPath = references[member]?.singleOrNull() ?: return false
                val ref = refPath.leaf as MemberReferenceTree
                val invocation = refPath.parentPath
                val call = invocation.leaf as? MethodInvocationTree ?: return false
                val selected = call.methodSelect as? MemberSelectTree ?: return false
                val statement = invocation.parentPath
                val block = statement.parentPath
                val constructor = block.parentPath
                val methodTree = constructor.leaf as? MethodTree ?: return false
                val ctor = trees.getElement(constructor) as? ExecutableElement ?: return false
                val receiver = TreePath(TreePath(invocation, selected), selected.expression)
                if (trees.getElement(invocation) != listen || !same(trees.getTypeMirror(receiver), bus) ||
                    !stockBus(receiver, ctor, owner) ||
                    (statement.leaf as? ExpressionStatementTree)?.expression !== call || methodTree.body !== block.leaf ||
                    ctor.kind != ElementKind.CONSTRUCTOR || ctor.enclosingElement != owner ||
                    call.arguments.singleOrNull() !== ref || call.typeArguments.isNotEmpty() ||
                    ref.mode != MemberReferenceTree.ReferenceMode.INVOKE || !ref.typeArguments.isNullOrEmpty() ||
                    (ref.qualifierExpression as? IdentifierTree)?.name?.contentEquals("this") != true) return false
                val target = trees.getTypeMirror(refPath) as? javax.lang.model.type.DeclaredType ?: return false
                return target.asElement() == consumer && target.typeArguments.size == 1 &&
                    same(target.typeArguments.single(), event)
            }
            fun guard(body: TreePath, parameter: VariableElement, owner: TypeElement): String? {
                val block = body.leaf as BlockTree
                val condition = block.statements.singleOrNull() as? IfTree ?: return null
                val actions = condition.thenStatement as? BlockTree ?: return null
                if (condition.elseStatement != null || actions.statements.isEmpty()) return null
                var path = TreePath(TreePath(body, condition), condition.condition)
                while (path.leaf is ParenthesizedTree) path = TreePath(path, (path.leaf as ParenthesizedTree).expression)
                fun receiver(method: ExecutableElement, count: Int): TreePath? {
                    val call = path.leaf as? MethodInvocationTree ?: return null
                    val selection = call.methodSelect as? MemberSelectTree ?: return null
                    if (trees.getElement(path) != method || call.arguments.size != count || call.typeArguments.isNotEmpty()) return null
                    return TreePath(TreePath(path, selection), selection.expression)
                }
                val readId = receiver(equals, 1) ?: return null
                val key = (path.leaf as MethodInvocationTree).arguments.single() as? IdentifierTree ?: return null
                val author = trees.getElement(TreePath(path, key)) as? VariableElement ?: return null
                if (author.kind != ElementKind.FIELD || author.enclosingElement != owner ||
                    Modifier.FINAL !in author.modifiers || !same(author.asType(), string)) return null
                if (directContext) {
                    val annotation = owner.annotationMirrors.singleOrNull { it.annotationType.asElement() == mod }
                        ?: return null
                    val registered = annotation.elementValues[modId]?.value as? String ?: return null
                    if (Modifier.STATIC !in author.modifiers || registered != author.constantValue ||
                        !registered.matches(Regex("[a-z][a-z0-9_]{1,63}"))) return null
                }
                path = readId
                path = receiver(getId, 0) ?: return null
                path = receiver(getConfig, 0) ?: return null
                if (path.leaf !is IdentifierTree || trees.getElement(path) != parameter ||
                    uses[parameter]?.singleOrNull()?.leaf !== path.leaf) return null
                return author.simpleName.toString()
            }
            for (methodPath in methods) {
                val declaration = methodPath.leaf as MethodTree
                val m = trees.getElement(methodPath) as? ExecutableElement ?: continue
                val p = m.parameters.singleOrNull() ?: continue
                if (!same(p.asType(), event)) continue
                val owner = m.enclosingElement as? TypeElement ?: continue
                val parameter = declaration.parameters.single()
                val name = parameter.type
                allowed.add(name)
                val start = pos.getStartPosition(unit, name)
                val end = pos.getEndPosition(unit, name)
                val key = declaration.body?.let { guard(TreePath(methodPath, it), p, owner) }
                if (m.kind != ElementKind.METHOD || m.modifiers != setOf(Modifier.PRIVATE) || m in calls ||
                    m.annotationMirrors.isNotEmpty() || p.annotationMirrors.isNotEmpty() || m.returnType.kind != TypeKind.VOID ||
                    m.typeParameters.isNotEmpty() || m.thrownTypes.isNotEmpty() || declaration.receiverParameter != null ||
                    owner.nestingKind != NestingKind.TOP_LEVEL || owner.kind != ElementKind.CLASS ||
                    owner.typeParameters.isNotEmpty() || owner.enclosedElements.count { it.simpleName == m.simpleName } != 1 ||
                    key == null || !subscribed(m, owner) || start < 0 || end <= start || end > input.text.length ||
                    input.text.substring(start.toInt(), end.toInt()) !in
                        (if (old) setOf(oldOwner, "ModConfig.ModConfigEvent") else setOf(newOwner))) {
                    refuse(name)
                } else {
                    val role = "owner-filter:${task.elements.getBinaryName(owner)}.${m.simpleName}:$key"
                    val edits = if (old) listOf(Edit(start.toInt(), end.toInt(), newOwner)) else emptyList()
                    hits.add(Hit(mark(name), role, edits))
                }
            }
            for (ref in uses[event].orEmpty()) if (ref.leaf !in allowed) refuse(ref.leaf)
            specs?.inspect(unit, input.text)?.let { plan ->
                // Do not combine two independent editing domains inside the same file.
                if (plan.role == null || hits.isNotEmpty()) refuse(plan.site) else {
                    hits.add(Hit(mark(plan.site), plan.role, plan.edits.map { Edit(it.start, it.end, it.replacement) }))
                }
            }
            Row(hits, emptyList(), blocked)
        }
    }

    /**
     * Share exactly the private event/guard/subscription proof with the
     * multi-role javac task. The caller must also bind the registration
     * graph to the descriptor and check every statement in the owner.
     */
    internal fun typedCallback(
        task: JavacTask, trees: Trees, old: Boolean, file: Path, unit: CompilationUnitTree, code: String,
    ): Pair<String, String> {
        require(directContext && !declarations && !packaged)
        val row = binder(task, trees, old, RuleExecution(), contextProfile)(Snapshot(file, code), unit)
        require(!row.blocked && row.imports.isEmpty())
        val hit = row.hits.single()
        val identity = requireNotNull(hit.role)
        require(identity.startsWith("owner-filter:"))
        val result = if (old) {
            val edit = hit.edits.single()
            code.replaceRange(edit.start, edit.end, edit.replacement)
        } else {
            require(hit.edits.isEmpty())
            code
        }
        return result to identity
    }

    companion object {
        const val profile = "forge-native-java-config-listener-v1"
        const val contextProfile = "forge-native-java-config-context-v1"
        const val declarationsProfile = "forge-native-java-config-declarations-v1"
        private val configPackages = setOf("com.electronwill.nightconfig", "org.apache.commons.lang3", "com.google.common")
        private const val configName = "net.minecraftforge.fml.config.ModConfig"
        private const val oldOwner = "$configName.ModConfigEvent"
        private const val oldBinary = "net.minecraftforge.fml.config.ModConfig\$ModConfigEvent"
        private const val newOwner = "net.minecraftforge.fml.event.config.ModConfigEvent"
    }
}
