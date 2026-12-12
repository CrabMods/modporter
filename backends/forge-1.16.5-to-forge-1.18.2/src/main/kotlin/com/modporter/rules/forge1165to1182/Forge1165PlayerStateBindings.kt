package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror

/**
 * A source-rebuilt API surface: direct player-carrying Forge events and
 * default-method integer state machines. A public setter is not a new
 * capability registration. No subscriber, storage provider or network codec
 * can enter this pass; in particular a concrete Forge EnergyStorage gains
 * INBTSerializable on the newer runtime and is NOT a nominal identity.
 */
internal class Forge1165PlayerStateBindings(
    private val task: JavacTask, private val trees: Trees,
    private val u: CompilationUnitTree, private val owner: TypeElement,
    private val cohort: Set<TypeElement>, private val old: Boolean,
    private val equipment: Forge1165ConfigSlotDefinitions? = null,
) {
    companion object {
        const val profile = "forge-native-java-player-model-v1"
        val archiveSuffix = listOf(
            setOf("8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"),
            setOf("81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9"),
        )
        val aliases = mapOf(
            "net.minecraft.entity.player.PlayerEntity" to "net.minecraft.world.entity.player.Player",
            "net.minecraft.inventory.EquipmentSlotType" to "net.minecraft.world.entity.EquipmentSlot",
            "net.minecraft.util.math.MathHelper" to "net.minecraft.util.Mth",
        )
        private const val eventClass = "net.minecraftforge.eventbus.api.Event"
        private const val cancelClass = "net.minecraftforge.eventbus.api.Cancelable"
        private const val energyContract = "net.minecraftforge.energy.IEnergyStorage"
        private val numeric = setOf(TypeKind.INT, TypeKind.DOUBLE, TypeKind.BOOLEAN)
    }

    private val public = setOf(Modifier.PUBLIC)
    private val api = setOf(Modifier.PUBLIC, Modifier.ABSTRACT)
    private val virtual = setOf(Modifier.PUBLIC, Modifier.DEFAULT)
    private val event = external(eventClass)
    private val base = external("java.lang.Object")
    private val energy = external(energyContract)
    private val natives = (if (old) aliases.keys else aliases.values).map { external(it) }
    private val player = natives[0]
    private val slot = natives[1]
    private val math = natives[2]
    private val names = if (equipment == null) aliases else aliases + Forge1165EquippedState.aliases
    private val fields = mutableSetOf<Element>()
    private var heldBy: Element? = null
    private var equippedRead = false
    private val writes = mutableSetOf<Element>()
    private val assigns = mutableSetOf<Element>()
    private val reads = mutableSetOf<Element>()
    private val imports = linkedSetOf<String>()
    private val spans = sortedMapOf<Int, Pair<Int, String>>()
    private val roles = mutableListOf<String>()
    private val forbidden = (base.enclosedElements + event.enclosedElements)
        .filter { it.kind == ElementKind.METHOD }.map { it.simpleName }.toSet()
    private val isEvent = task.types.isSameType(owner.superclass, event.asType())
    private val isApi = owner.kind == ElementKind.INTERFACE
    private fun external(key: String) = requireNotNull(task.elements.getTypeElement(key)).also { require(trees.getPath(it) == null) }
    private fun sym(t: Tree) = requireNotNull(trees.getElement(requireNotNull(TreePath.getPath(u, t))))
    private fun type(t: Tree) = requireNotNull(trees.getTypeMirror(requireNotNull(TreePath.getPath(u, t))))
    private fun canonical(t: TypeMirror) = t.toString().let { names[it] ?: it }
    private fun role(e: Element) = e.enclosingElement.toString() + "#" + e.simpleName
    private fun direct(t: Tree): Element { require(t is IdentifierTree); return sym(t) }
    private fun take(t: Tree, before: String, after: String) {
        if (!old || before == after) return
        val from = trees.sourcePositions.getStartPosition(u, t).toInt()
        val to = trees.sourcePositions.getEndPosition(u, t).toInt()
        require(from >= 0 && to > from && t.toString() == before &&
            u.sourceFile.getCharContent(true).subSequence(from, to).toString() == before)
        require(spans.put(from, to to after) == null)
    }
    private fun named(t: Tree, expected: TypeElement) {
        require(direct(t) == expected)
        val name = expected.qualifiedName.toString()
        if (owner.enclosingElement != expected.enclosingElement && expected.enclosingElement.toString() != "java.lang") {
            imports.add(name)
        }
        names[name]?.let { take(t, expected.simpleName.toString(), it.substringAfterLast('.')) }
    }
    private fun value(t: Tree, expected: TypeMirror, allowVoid: Boolean = false) {
        if (expected.kind in numeric || allowVoid && expected.kind == TypeKind.VOID) {
            require(t is PrimitiveTypeTree && t.primitiveTypeKind == expected.kind)
        } else {
            val target = (expected as DeclaredType).asElement() as TypeElement
            require(target == player || target == slot)
            named(t, target)
        }
    }
    private fun self(t: Tree) {
        require(t is IdentifierTree && t.name.contentEquals("this") && task.types.isSameType(type(t), owner.asType()))
    }
    private fun own(t: Tree): Element {
        val ref = t as MemberSelectTree
        self(ref.expression)
        return sym(t).also { require(it in fields) }
    }
    private fun field(n: VariableTree) {
        val v = sym(n)
        require(!isApi && v.kind == ElementKind.FIELD && n.initializer == null &&
            n.modifiers.annotations.isEmpty() && fields.add(v) &&
            (v.modifiers == setOf(Modifier.PRIVATE) || v.modifiers == setOf(Modifier.PRIVATE, Modifier.FINAL)))
        if (v.asType().kind !in numeric) {
            require((isEvent || equipment != null) && Modifier.FINAL in v.modifiers &&
                task.types.isSameType(v.asType(), player.asType()))
            if (equipment != null) {
                require(!isEvent && heldBy == null)
                heldBy = v
            }
        }
        value(n.type, v.asType())
        roles.add("field:" + v.simpleName + ":" + canonical(v.asType()))
    }

    fun bind(code: String): Pair<String, List<String>> {
        val c = u.typeDecls.single() as ClassTree
        require(c.typeParameters.isEmpty() && c.members.all { it is MethodTree || it is VariableTree })
        require(owner.modifiers == if (isApi) api else if (Modifier.FINAL in owner.modifiers) public + Modifier.FINAL else public)
        require(if (isEvent) !isApi && c.implementsClause.isEmpty() else c.extendsClause == null)
        if (isEvent) named(c.extendsClause, event)
        val parents = c.implementsClause.map {
            val p = direct(it) as TypeElement
            require(p.kind == ElementKind.INTERFACE && (p in cohort || isApi && p == energy))
            named(it, p)
            p
        }
        require(isApi || isEvent || parents.isNotEmpty() && task.types.isSameType(owner.superclass, base.asType()))
        roles.add("model:" + owner.qualifiedName + ":" + owner.kind + ":" + isEvent + ":" + parents)
        for (n in c.modifiers.annotations) {
            val a = direct(n.annotationType) as TypeElement
            require(n.arguments.isEmpty() && (isEvent && a == external(cancelClass) || a == external("java.lang.Deprecated")))
            named(n.annotationType, a)
            roles.add("annotated:" + a.qualifiedName)
        }
        c.members.filterIsInstance<VariableTree>().forEach { field(it) }
        val members = c.members.filterIsInstance<MethodTree>()
        require(members.isNotEmpty() && members.count { it.returnType == null } == if (isApi) 0 else 1)
        for (n in members) method(n)
        if (isEvent) {
            require(fields.count { task.types.isSameType(it.asType(), player.asType()) } == 1 &&
                assigns == fields && reads == fields && writes == fields.filter { Modifier.FINAL !in it.modifiers }.toSet())
        }
        if (equipment != null) require(equippedRead && assigns == setOf(requireNotNull(heldBy))) {
            "A stored wearer and one live enchantment lookup are required"
        }
        require(imports == u.imports.map { it.qualifiedIdentifier.toString() }.toSet())
        for (n in u.imports) {
            val t = n.qualifiedIdentifier
            val before = t.toString()
            names[before]?.let { take(t, before, it) }
        }
        var text = code
        var limit = text.length
        for ((start, edit) in spans.entries.reversed()) {
            require(edit.first <= limit)
            text = text.replaceRange(start, edit.first, edit.second)
            limit = start
        }
        return text to roles
    }

    private fun method(n: MethodTree) {
        val m = sym(n) as ExecutableElement
        val ctor = m.kind == ElementKind.CONSTRUCTOR
        require(ctor == (n.returnType == null) && m.simpleName !in forbidden &&
            m.typeParameters.isEmpty() && !m.isVarArgs && n.receiverParameter == null &&
            m.thrownTypes.isEmpty() && n.defaultValue == null)
        if (!ctor) value(n.returnType, m.returnType, true)
        require(if (isApi) m.modifiers == api || m.modifiers == virtual else m.modifiers == public)
        val abstract = Modifier.ABSTRACT in m.modifiers
        require((n.body == null) == abstract)
        val signature = m.parameters.map { canonical(it.asType()) } + canonical(m.returnType)
        for ((parameter, p) in n.parameters.zip(m.parameters)) {
            require(parameter.modifiers.annotations.isEmpty() && sym(parameter) == p)
            value(parameter.type, p.asType())
        }
        roles.add("member:" + m.simpleName + ":" + signature + ":" + m.modifiers)
        val overrides = !isApi && !isEvent && !ctor
        if (overrides) {
            val annotation = n.modifiers.annotations.single()
            require(direct(annotation.annotationType) == external("java.lang.Override") && annotation.arguments.isEmpty())
            val contracts = cohort.filter { it.kind == ElementKind.INTERFACE }.flatMap { api ->
                api.enclosedElements.filterIsInstance<ExecutableElement>().filter { task.elements.overrides(m, it, owner) }
            }
            require(contracts.size == 1) { "An implementation must bind one source API contract" }
            roles.add("override:" + role(contracts.single()))
        } else require(n.modifiers.annotations.isEmpty())
        if (abstract) return
        var body = requireNotNull(n.body).statements.toList()
        if (ctor) {
            val line = body.first() as ExpressionStatementTree
            val init = line.expression as MethodInvocationTree
            require(init.methodSelect.toString() == "super" && init.arguments.isEmpty() && init.typeArguments.isEmpty() &&
                sym(init).enclosingElement == (if (isEvent) event else base) &&
                trees.sourcePositions.getEndPosition(u, init) == -1L)
            body = body.drop(1)
        }
        require(body.isNotEmpty())
        if (isEvent) eventMember(m, ctor, body)
        else {
            require(m.returnType.kind in numeric + TypeKind.VOID)
            if (equipment != null && body.first() is VariableTree) {
                require(!equippedRead && !isApi && !ctor)
                val reader = Forge1165EquippedState(task, trees, u, equipment, player, slot, requireNotNull(heldBy),
                    ::named, old)
                roles.addAll(reader.bind(m, body))
                equippedRead = true
                return
            }
            for (line in body) when (line) {
                is ReturnTree -> {
                    require(line === body.last() && line.expression != null)
                    evaluate(line.expression, m)
                }
                is ExpressionStatementTree -> when (val statement = line.expression) {
                    is AssignmentTree -> {
                        val target = statement.variable
                        val value = if (target is IdentifierTree) {
                            direct(target).also { require(it in m.parameters) }
                        } else own(target)
                        if (value == heldBy) {
                            require(ctor && line === body.first() && assigns.add(value))
                            val wearer = direct(statement.expression)
                            require(wearer in m.parameters && task.types.isSameType(wearer.asType(), player.asType()))
                            roles.add("wearer:" + role(value) + ":" + m.parameters.indexOf(wearer))
                        } else {
                            require(value.asType().kind in numeric)
                            roles.add("assign:" + role(value))
                            evaluate(statement.expression, m)
                        }
                    }
                    is MethodInvocationTree -> {
                        require(type(statement).kind == TypeKind.VOID)
                        evaluate(statement, m)
                    }
                    else -> error("State update is not a direct assignment")
                }
                else -> error("Unsupported program branch inside a state update")
            }
        }
    }

    private fun eventMember(m: ExecutableElement, ctor: Boolean, body: List<StatementTree>) {
        if (!ctor && m.returnType.kind != TypeKind.VOID) {
            val read = own((body.single() as ReturnTree).expression)
            require(m.parameters.isEmpty() && reads.add(read) && task.types.isSameType(m.returnType, read.asType()))
            roles.add("event-read:" + role(read))
            return
        }
        val args = mutableSetOf<Element>()
        if (!ctor) require(body.size == 1 && m.parameters.size == 1)
        for (n in body) {
            val set = (n as ExpressionStatementTree).expression as AssignmentTree
            val field = own(set.variable)
            val input = direct(set.expression)
            require(input in m.parameters && task.types.isSameType(input.asType(), field.asType()))
            args.add(input)
            if (ctor) require(assigns.add(field)) else require(writes.add(field))
            roles.add("event-set:" + role(field) + ":" + m.parameters.indexOf(input))
        }
        require(args == m.parameters.toSet())
    }

    private fun evaluate(t: ExpressionTree, method: ExecutableElement) {
        when (t) {
            is LiteralTree -> require(type(t).kind in numeric)
            is IdentifierTree -> require(direct(t) in method.parameters && type(t).kind in numeric)
            is MemberSelectTree -> {
                val field = own(t)
                require(field != heldBy)
                roles.add("read:" + role(field))
            }
            is BinaryTree -> {
                require(t.kind == Tree.Kind.PLUS || t.kind == Tree.Kind.MINUS)
                require(type(t).kind == TypeKind.INT && type(t.leftOperand).kind == TypeKind.INT &&
                    type(t.rightOperand).kind == TypeKind.INT)
                evaluate(t.leftOperand, method)
                evaluate(t.rightOperand, method)
            }
            is MethodInvocationTree -> {
                val called = sym(t) as ExecutableElement
                val select = t.methodSelect as MemberSelectTree
                require(t.typeArguments.isEmpty() && !called.isVarArgs && called.parameters.size == t.arguments.size)
                if (called.enclosingElement == math) {
                    named(select.expression, math)
                    require(called.simpleName.contentEquals("clamp") && called.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) &&
                        called.parameters.size == 3 && called.returnType.kind == TypeKind.INT &&
                        called.parameters.all { it.asType().kind == TypeKind.INT } &&
                        t.arguments.all { type(it).kind == TypeKind.INT } && trees.getPath(called) == null)
                    roles.add("clamp:(III)I")
                } else {
                    self(select.expression)
                    require(called.enclosingElement in cohort && Modifier.STATIC !in called.modifiers &&
                        called.returnType.kind in numeric + TypeKind.VOID &&
                        called.parameters.all { it.asType().kind in numeric })
                    roles.add("call:" + role(called) + ":" + called.asType())
                }
                for (arg in t.arguments) evaluate(arg, method)
            }
            else -> error("Unproven body in player state API")
        }
    }
}
