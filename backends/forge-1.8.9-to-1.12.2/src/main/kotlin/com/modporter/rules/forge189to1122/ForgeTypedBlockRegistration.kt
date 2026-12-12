package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.ExecutableType
import javax.lang.model.type.TypeKind

/** Only direct, non-vararg 2318 registration calls. A live Class parameter is not a constructor proof. */
internal object ForgeTypedBlockRegistration {
    const val profile = "forge1122-typed-incremental-fresh-blocks-v1"
    const val gameplay = "forge1122-typed-incremental-biome-labels-fresh-blocks-v1"
    const val module = "forge1122-native-block-registration-runtime/1"
    const val sha = "c9cb857a3349ab3759ab35788c7fbc8f746252a3ba94f2e90cdab66d9ab18981"
    const val prefix = "freshBlock|"
    const val helper = "com.modporter.runtime.forge1122.registration.NativeBlockRegistration"
    const val abi = "forge1122-native-block-registration/1"
    private const val registry = "net.minecraftforge.fml.common.registry.GameRegistry"
    private const val block = "net.minecraft.block.Block"
    private const val string = "java.lang.String"
    private const val itemClass = "java.lang.Class<? extends net.minecraft.item.ItemBlock>"
    private val operations = mapOf(
        "ItemBlock" to "standard", "ItemAnvilBlock" to "anvil", "ItemLilyPad" to "lily",
        "ItemCloth" to "cloth", "ItemPiston" to "piston", "ItemSnow" to "snow"
    )
    private val literalKey = Regex("(?:[a-z0-9_.-]+:)?[a-zA-Z0-9_./-]+")
    data class Site(val from: Int, val to: Int, val line: Int, val replacement: String, val binding: String, val createsItem: Boolean,
                    val directFactory: Boolean, val pending: ForgeTypedClientModelBoundary.Pending?)
    data class Open(val from: Int, val to: Int, val line: Int, val source: String, val binding: String)
    data class Proof(val sites: List<Site>, val deferred: List<Open>, val nameOverrides: List<Int>)

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean,
                incremental: Boolean, directFactories: Boolean = false, clientOwner: Boolean = false): Proof {
        val factories = if (directFactories) ForgeTypedItemFactory(scope, clientOwner) else null
        val (file, unit, trees) = scope
        val sites = mutableListOf<Site>()
        val deferred = mutableListOf<Open>()
        val nameOverrides = mutableListOf<Int>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t),
            "Require a statically selected fresh registration, a direct Block and a bound String name")
        fun expect(t: Tree, ok: Boolean) { if (!ok) hold(t) }
        fun raw(t: Tree): String {
            val first = start(t)
            val last = end(t)
            expect(t, first >= 0 && last in (first + 1)..text.length)
            return text.substring(first, last)
        }
        fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        fun element(t: Tree) = trees.getElement(path(t))
        fun binary(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun exactType(t: Tree, name: String): Boolean {
            val type = trees.getTypeMirror(path(t)) as? DeclaredType ?: return false
            return binary(type.asElement(), name) && type.typeArguments.isEmpty()
        }
        fun signature(t: MethodInvocationTree, owner: String, name: String, params: List<String>, result: String) {
            val method = element(t) as? ExecutableElement ?: hold(t)
            val actual = trees.getTypeMirror(path(t.methodSelect)) as? ExecutableType ?: hold(t)
            val stat = owner == registry || owner == helper
            expect(t, binary(method.enclosingElement, owner) && method.simpleName.contentEquals(name) &&
                t.typeArguments.isEmpty() && method.typeParameters.isEmpty() && !method.isVarArgs &&
                Modifier.PUBLIC in method.modifiers && (Modifier.STATIC in method.modifiers) == stat &&
                method.parameters.map { it.asType().toString() } == params &&
                actual.parameterTypes.map { it.toString() } == params && method.returnType.toString() == result &&
                actual.returnType.toString() == result && exactType(t, result))
        }
        fun variable(t: Tree, expected: String): VariableElement {
            val id = t as? IdentifierTree ?: hold(t)
            val v = element(t) as? VariableElement ?: hold(t)
            val decl = trees.getPath(v) ?: hold(t)
            val directStaticBlock = expected == block && v.kind == ElementKind.FIELD &&
                Modifier.STATIC in v.modifiers && v.enclosingElement is TypeElement
            expect(t, (directStaticBlock || v.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE)) &&
                decl.compilationUnit === unit && decl.leaf is VariableTree && raw(t) == id.name.toString() &&
                v.asType().toString() == expected && (expected == itemClass || exactType(t, expected)))
            return v
        }
        fun binding(v: VariableElement) = v.kind.name + ":" + line(trees.getPath(v).leaf) + ":" +
            v.simpleName + ":" + v.asType()
        fun nameRole(t: ExpressionTree, b: VariableElement): String {
            if (t is MemberSelectTree && factories != null) return factories.field(t)
            if (t is IdentifierTree) return binding(variable(t, string))
            if (t is LiteralTree) {
                val s = t.value as? String ?: hold(t)
                expect(t, literalKey.matches(s) && raw(t) == "\"$s\"" && exactType(t, string))
                return "literal:" + s
            }
            val call = t as? MethodInvocationTree ?: hold(t)
            val selected = call.methodSelect as? MemberSelectTree ?: hold(t)
            fun getter(x: ExpressionTree) {
                val read = x as? MethodInvocationTree ?: hold(x)
                val member = read.methodSelect as? MemberSelectTree ?: hold(read)
                signature(read, block, "getUnlocalizedName", emptyList(), string)
                expect(read, read.arguments.isEmpty() && variable(member.expression, block) == b)
            }
            return when (selected.identifier.toString()) {
                "getUnlocalizedName" -> { getter(call); "getter" }
                "substring" -> {
                    signature(call, string, "substring", listOf("int"), string)
                    getter(selected.expression)
                    expect(call, call.arguments.size == 1 && raw(call.arguments.single()) == "5")
                    "substring"
                }
                "replace" -> {
                    signature(call, string, "replace", List(2) { "java.lang.CharSequence" }, string)
                    getter(selected.expression)
                    expect(call, call.arguments.map(::raw) == listOf("\"tile.\"", "\"\""))
                    "replace"
                }
                else -> hold(call)
            }
        }
        fun literalFactory(t: ExpressionTree): String {
            if (t.kind == Tree.Kind.NULL_LITERAL && raw(t) == "null") return "noItem"
            val literal = t as? MemberSelectTree ?: hold(t)
            val id = literal.expression as? IdentifierTree ?: hold(t)
            val simple = id.name.toString()
            expect(t, literal.identifier.contentEquals("class") && raw(t) == "$simple.class" &&
                binary(element(id), "net.minecraft.item.$simple"))
            return operations[simple] ?: hold(t)
        }
        fun registration(t: MethodInvocationTree, at: TreePath, legacy: Boolean) {
            val select = t.methodSelect as? MemberSelectTree ?: hold(t)
            val base = select.expression
            expect(t, at.parentPath.leaf is ExpressionStatementTree &&
                binary(element(base), if (legacy) registry else helper) && t.typeArguments.isEmpty() &&
                raw(base) == (if (legacy) "GameRegistry" else helper))
            val hostPath = generateSequence(at.parentPath) { it.parentPath }.firstOrNull {
                it.leaf is MethodTree || it.leaf is LambdaExpressionTree || it.leaf is ClassTree
            } ?: hold(t)
            val host = hostPath.leaf as? MethodTree ?: hold(t)
            val method = trees.getElement(hostPath) as? ExecutableElement ?: hold(t)
            val type = method.enclosingElement as? TypeElement ?: hold(t)
            expect(t, type.nestingKind == NestingKind.TOP_LEVEL && type.typeParameters.isEmpty() &&
                method.typeParameters.isEmpty() && !method.isVarArgs)
            val args = t.arguments
            val targetFactory = !legacy && factories != null && select.identifier.contentEquals("custom")
            expect(t, if (targetFactory) args.size == 4 else args.size == 3 || legacy && args.size == 2)
            if (legacy && old) signature(t, registry, "registerBlock",
                if (args.size == 2) listOf(block, string) else listOf(block, itemClass, string), block)
            val b = args[if (legacy) 0 else 1]
            val blockVar = variable(b, block)
            // Preserve both reads of an unqualified, same-owner static Block. An evaluated
            // receiver, inherited field or static import cannot establish this contract.
            if (blockVar.kind == ElementKind.FIELD) expect(b, blockVar.enclosingElement == type)
            val key = if (targetFactory) args[2] else args.last()
            val role = nameRole(key, blockVar)
            val evidence = listOf(type.qualifiedName, method.simpleName, method.parameters.map { it.asType() },
                method.returnType, binding(blockVar), role).joinToString("/")
            if (legacy && args.size == 3 && args[1] is IdentifierTree) {
                // Keep the complete, unrelated open wrapper byte-for-byte in the incremental profile.
                // A public API without internal callers does not become a closed constructor roster.
                val token = variable(args[1], itemClass)
                expect(t, incremental && method.returnType.kind == TypeKind.VOID &&
                    host.body?.statements?.singleOrNull() === at.parentPath.leaf &&
                    token.kind == ElementKind.PARAMETER && token.enclosingElement == method &&
                    blockVar.kind == ElementKind.PARAMETER && blockVar.enclosingElement == method)
                deferred += Open(start(t), end(t), line(t), raw(host), evidence + "/" + binding(token))
                return
            }
            expect(t, legacy == old)
            val literal = if (old && args.size == 3) args[1] as? MemberSelectTree else null
            val factory = when {
                targetFactory -> requireNotNull(factories).fromAdapter(args[3])
                factories != null && literal != null && trees.getPath(element(literal.expression) ?: hold(t)) != null -> {
                    expect(t, raw(literal) == literal.expression.toString() + ".class")
                    factories.fromLiteral(literal,type)
                }
                else -> null
            }
            if (factory != null) expect(t, Modifier.STATIC in method.modifiers && '$' !in type.qualifiedName.toString())
            val operation = if (old) {
                val op = if (factory != null) "custom" else if (args.size == 2) "standard" else literalFactory(args[1])
                val leading = if (args.size == 2) raw(b) else raw(b) + ", " + raw(args[1])
                expect(t, text.substring(start(t), start(key)) == "GameRegistry.registerBlock($leading, ")
                op
            } else {
                val op = select.identifier.toString()
                expect(t, (targetFactory || op in operations.values || op == "noItem") && (args[0] as? LiteralTree)?.value == abi)
                val params = listOf(string, block, string) + if (targetFactory) listOf(ForgeTypedItemFactory.api) else emptyList()
                signature(t, helper, op, params, block)
                op
            }
            val adapter = if (factory == null) "" else ", " + factory.expression()
            val output = "$helper.$operation(\"$abi\", " + raw(b) + ", " + raw(key) + adapter + ")"
            expect(t, if (old) text.substring(end(key), end(t)) == ")" else raw(t) == output)
            val proof = if (factory == null) "" else "/${factory.type}/${factory.witness}/${factory.contracts}"
            sites += Site(start(t), end(t), line(t), output, "$evidence/$operation$proof", operation != "noItem", factory != null,
                factory?.pending)
        }

        val pkg = unit.packageName?.toString().orEmpty()
        require(!old || helper !in text && !pkg.startsWith(helper.substringBeforeLast('.'))) {
            "Competing block registration helper"
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitClass(t: ClassTree, v: Unit?) {
                if (directFactories && '$' in t.simpleName.toString()) hold(t)
                // On 2859 a remap event rebuilds the statistics. A registered item can then
                // request the block's virtual name four more times than on 2318. A harmless-
                // looking item registration cannot move arbitrary side effects into that event.
                var type = trees.getElement(currentPath) as? TypeElement ?: hold(t)
                val seen = mutableSetOf<TypeElement>()
                var altered = false
                while (true) {
                    if (!seen.add(type)) hold(t)
                    if (binary(type, block)) {
                        if (altered) nameOverrides += line(t)
                        break
                    }
                    if (type.enclosedElements.filterIsInstance<ExecutableElement>().any { method ->
                        method.kind == ElementKind.METHOD && method.parameters.isEmpty() &&
                            (method.simpleName.contentEquals("getUnlocalizedName") || method.simpleName.contentEquals("func_149739_a"))
                    }) altered = true
                    val parent = type.superclass
                    if (parent.kind == TypeKind.NONE) break
                    if (parent.kind != TypeKind.DECLARED) hold(t)
                    type = (parent as DeclaredType).asElement() as? TypeElement ?: hold(t)
                }
                super.visitClass(t, v)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                val owner = (trees.getElement(currentPath) as? ExecutableElement)?.enclosingElement
                val select = t.methodSelect as? MemberSelectTree
                val name = select?.identifier?.toString() ?: t.methodSelect.toString()
                if (name == "registerBlock" && (binary(owner, registry) ||
                        select?.expression?.toString() == "GameRegistry")) {
                    registration(t, currentPath, true)
                } else if (binary(owner, helper)) {
                    registration(t, currentPath, false)
                }
                super.visitMethodInvocation(t, v)
            }
            override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                val m = trees.getElement(currentPath) as? ExecutableElement
                if (t.name.contentEquals("registerBlock") && binary(m?.enclosingElement, registry)) hold(t)
                super.visitMemberReference(t, v)
            }
        }.scan(unit, Unit)
        return Proof(sites, deferred, nameOverrides)
    }
}
